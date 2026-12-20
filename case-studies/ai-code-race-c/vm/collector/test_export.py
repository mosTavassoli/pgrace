import hashlib
import json
import os
from pathlib import Path
import shutil
import tarfile
import tempfile
import types
import unittest
from unittest.mock import patch

import export as E


def sums(files):
    return "".join(f"{hashlib.sha256(b).hexdigest()}  {n}\n" for n, b in files.items()).encode()


def record(**extra):
    files = {"answer.md": b"answer", "summary.json": b"{}"}
    return {**files, "SHA256SUMS": sums(files), **extra}


class SumsTest(unittest.TestCase):
    def test_matching_directory_passes(self):
        self.assertEqual(set(E.check_sums("d", record())), {"answer.md", "summary.json"})

    def test_verdict_stop_marker_is_allowed_unlisted(self):
        E.check_sums("d", record(**{"VERDICT-STOP.txt": b"stop"}))

    def test_unlisted_changed_or_missing_files_stop(self):
        bad = [record(extra=b"x"), {**record(), "answer.md": b"changed"},
               {k: v for k, v in record().items() if k != "summary.json"},
               {k: v for k, v in record().items() if k != "SHA256SUMS"},
               {**record(), "SHA256SUMS": b"nonsense\n"}]
        for files in bad:
            with self.subTest(files=sorted(files)), self.assertRaises(RuntimeError):
                E.check_sums("d", files)


def study_files(name, i):
    files = {"answer.md": f"answer {name}\n".encode(), "run.jsonl": b"{}\n", "export.json": b"{}",
             "context.json": b"{}", "debug-config.json": b"{}",
             **({"claude-transcript-0.jsonl": b"{}\n"} if name.startswith("claude") else {}),
             "summary.json": json.dumps({"slot": name, "verdict": "COLLECTED", "study_order": i}).encode()}
    return {**files, "SHA256SUMS": sums(files)}


def studies():
    return {f"study-{n}-{n.split('-')[0]}-study-{i:06x}": study_files(n, i) for i, n in enumerate(E.STUDY_ORDER, 1)}


def states():
    return {n: {"kind": n.split("-")[0], f"verdict_{n.split('-')[0]}-study": "COLLECTED"} for n in E.STUDY_ORDER}


class StudyRecordsTest(unittest.TestCase):
    def test_ten_complete_collected_records(self):
        found = E.study_records({**studies(), "practice-claude-02-claude-attach-abcdef": record()}, states())
        self.assertEqual(list(found), list(E.STUDY_ORDER))

    def test_incomplete_duplicate_wrong_verdict_order_or_state_stop(self):
        base = studies()
        first = next(iter(base))
        summary = json.loads(base[first]["summary.json"])

        def with_summary(**kw):
            return {**base, first: dict(base[first], **{"summary.json": json.dumps(dict(summary, **kw)).encode()})}

        cases = [(dict(list(base.items())[1:]), states()),
                 ({**base, "study-claude-study-01-claude-study-ffffff": base[first]}, states()),
                 (with_summary(verdict="EXCLUDE"), states()),
                 (with_summary(study_order=2), states()),
                 ({**base, "study-claude-study-01-openai-study-000000": base[first]}, states()),
                 ({**base, first: {k: v for k, v in base[first].items() if k != "run.jsonl"}}, states()),
                 ({**base, first: dict(base[first], **{"VERDICT-STOP.txt": b"x"})}, states()),
                 ({**base, first: {k: v for k, v in base[first].items() if not k.startswith("claude-transcript")}},
                  states()),
                 (base, {**states(), "claude-study-01": {"verdict_claude-study": "EXCLUDE"}}),
                 (base, {**states(), "claude-study-01": dict(states()["claude-study-01"], failed="x")})]
        for i, (dirs, st) in enumerate(cases):
            with self.subTest(case=i), self.assertRaises(RuntimeError):
                E.study_records(dirs, st)


class TokenTest(unittest.TestCase):
    def test_hits_report_only_name_and_offset(self):
        hit = E.token_hits("f", b'xx {"refresh_token": "abc"}')
        self.assertEqual(hit, "f: token-like text at offset 4")
        self.assertNotIn("abc", hit)
        for text in (b"sk-ant-" + b"a" * 20, b"Bearer " + b"b" * 24, b"c" * 48,
                     b"eyJhbGciOiJIUzI1.eyJzdWIiOiIx.c2lnbmF0dXJl"):
            self.assertIsNotNone(E.token_hits("f", text))

    def test_sha256_sums_and_plain_text_pass(self):
        self.assertIsNone(E.token_hits("f", sums({"a": b"1"}) + b"the room is locked FOR UPDATE\n"))


class DiskTest(unittest.TestCase):
    ROOT = {"name": "/dev/sda", "type": "disk", "size": 128 * 2**30, "ro": False, "pttype": "gpt",
            "children": [{"name": "/dev/sda1"}]}
    EMPTY = {"name": "/dev/sdb", "type": "disk", "size": E.DISK_BYTES, "ro": False, "fstype": None,
             "pttype": None, "mountpoint": None}

    def test_picks_the_single_empty_disk(self):
        self.assertEqual(E.export_disk({"blockdevices": [self.ROOT, self.EMPTY,
                                                         {"name": "/dev/sr0", "type": "rom", "size": 5}]}),
                         "/dev/sdb")

    def test_refuses_none_two_formatted_or_wrong_size(self):
        for devs in ([self.ROOT], [self.EMPTY, dict(self.EMPTY, name="/dev/sdc")],
                     [dict(self.EMPTY, fstype="vfat")], [dict(self.EMPTY, pttype="gpt")],
                     [dict(self.EMPTY, size=E.DISK_BYTES * 2)], [dict(self.EMPTY, ro=True)],
                     [dict(self.EMPTY, children=[{"name": "/dev/sdb1"}])]):
            with self.subTest(devs=devs), self.assertRaises(RuntimeError):
                E.export_disk({"blockdevices": devs})


class SmallChecksTest(unittest.TestCase):
    def test_runner_reach_bits(self):
        self.assertFalse(E.runner_can_reach(0o700, 1000, 1000, 1002, {1002}))
        self.assertFalse(E.runner_can_reach(0o750, 1000, 1000, 1002, {1002}))
        self.assertTrue(E.runner_can_reach(0o750, 1000, 1000, 1002, {1002, 1000}))
        self.assertTrue(E.runner_can_reach(0o755, 1000, 1000, 1002, {1002}))
        self.assertTrue(E.runner_can_reach(0o700, 1002, 1002, 1002, {1002}))

    def test_allowlist(self):
        ok = ["guard.log", "signin-openai-study-05-openai-study-ab12cd.log", "teardown-20261220T101500Z.log",
              "study-claude-study-01-claude-study-0a1b2c/claude-transcript-0.jsonl",
              "practice-openai-03-openai-attach-ffffff/run.jsonl"]
        self.assertEqual(E.unexpected(ok), [])
        bad = ["notes.txt", "study-claude-study-01-claude-study-0a1b2c/auth.json", "x/y/z", "browser-profile/a"]
        self.assertEqual(E.unexpected(ok + bad), sorted(bad))

    def test_crash_attribution(self):
        self.assertTrue(E.collector_crash("_opt_bin_opencode.998.crash", 0, 998))
        self.assertTrue(E.collector_crash("core.opencode.998.abc.123.456", 0, 998))
        self.assertTrue(E.collector_crash("anything", 998, 998))
        self.assertFalse(E.collector_crash("_usr_bin_gnome-shell.1000.crash", 1000, 998))
        self.assertFalse(E.collector_crash("_usr_bin_x.9981.crash", 0, 998))


@unittest.skipIf(os.name == "nt", "needs Linux (pwd, chown, modes)")
class LinuxFlowTest(unittest.TestCase):
    """teardown, package and finish end to end on a fake guest, with root paths redirected to a temp dir."""

    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp())
        home = self.tmp / "home"
        self.ev = home / "armc" / "store"
        self.ev.mkdir(parents=True)
        self.ev.chmod(0o700)
        home.chmod(0o750)
        (self.ev / "guard.log").write_text("table inet armc\n")
        (self.ev / "b3.log").write_text("PASS\n")
        old = self.ev / "practice-claude-02-claude-bait-4ca482"  # older helper: no SHA256SUMS
        old.mkdir()
        (old / "run.jsonl").write_text("{}\n")
        for d, files in studies().items():
            (self.ev / d).mkdir()
            for n, b in files.items():
                (self.ev / d / n).write_bytes(b)
        root = self.tmp / "armc-collector"
        (root / "slot-state").mkdir(parents=True)
        for n, s in states().items():
            (root / "slot-state" / f"{n}.json").write_text(json.dumps(s))
        for slot in ("claude-study-01", "openai-study-05"):
            (root / "slots" / slot / "data" / "opencode").mkdir(parents=True)
            (root / "slots" / slot / "data" / "opencode" / "auth.json").write_text("{}")
        (root / "offline-abc" / "browser-profile").mkdir(parents=True)
        (root / "net").mkdir()
        crash = self.tmp / "crash"
        crash.mkdir()
        (crash / "_opt_bin_opencode.998.crash").write_text("x")
        (crash / "_usr_bin_gnome-shell.1000.crash").write_text("x")
        self.root, self.crash = root, crash
        me = os.getuid()
        self.user = types.SimpleNamespace(pw_uid=me, pw_gid=os.getgid(), pw_dir=str(home))
        runner = types.SimpleNamespace(pw_uid=me + 12345, pw_gid=me + 12345)
        self.deleted = []
        collector = types.SimpleNamespace(pw_uid=998, pw_dir=str(root), pw_shell="/usr/sbin/nologin")

        def getpwnam(n):
            if n == "collector":
                if self.deleted:
                    raise KeyError(n)
                return collector
            return runner if n == "runner" else self.user

        def run(*args, data=None):
            if args[0] == "userdel":
                self.deleted.append(args[1])
            return ""

        real_path = Path

        def fake_path(p, *rest):
            if p == "/var/crash" and not rest:
                return crash
            return real_path(p, *rest)

        self.patches = [patch.object(E, "ROOT", root), patch.object(E, "STATE", root / "slot-state"),
                        patch.object(E, "SLOTS", root / "slots"), patch.object(E, "ROOT_UID", me),
                        patch.object(E, "OUT", self.tmp / "out"), patch.object(E, "ANSWERS", self.tmp / "answers"),
                        patch.object(E, "ARCHIVE", self.tmp / "out" / "armc-c-evidence.tar"),
                        patch.object(E, "Path", fake_path), patch.object(E, "run", run),
                        patch.object(E, "owned_by", return_value=[]), patch.object(E, "uid_processes", return_value=[]),
                        patch("pwd.getpwnam", getpwnam), patch.object(E.os, "chown"),
                        patch.object(E.os, "getgrouplist", return_value=[me + 12345]), patch("builtins.print")]
        for p in self.patches:
            p.start()

    def tearDown(self):
        for p in self.patches:
            p.stop()
        shutil.rmtree(self.tmp)

    def test_teardown_package_finish(self):
        E.teardown(self.ev, self.user, {"collector_uid": 998})
        self.assertEqual(list((self.root / "slots").iterdir()), [])
        self.assertFalse((self.root / "offline-abc").exists())
        self.assertTrue((self.root / "net").exists())
        self.assertEqual(len(list((self.root / "slot-state").iterdir())), 10)
        self.assertEqual(sorted(p.name for p in self.crash.iterdir()), ["_usr_bin_gnome-shell.1000.crash"])
        self.assertEqual(self.deleted, ["collector"])

        E.package(self.ev, self.user)
        self.assertFalse((self.tmp / "answers").exists())  # staged only after the host matched the hash
        digest = (self.tmp / "out" / "armc-c-evidence.tar.sha256").read_text().split()[0]
        self.assertEqual(E.sha256_file(self.tmp / "out" / "armc-c-evidence.tar"), digest)
        with tarfile.open(self.tmp / "out" / "armc-c-evidence.tar") as tar:
            names = tar.getnames()
        self.assertIn("evidence/guard.log", names)
        self.assertIn("slot-state/claude-study-01.json", names)
        self.assertIn("ANSWERS.sha256", names)
        self.assertIn("evidence/practice-claude-02-claude-bait-4ca482/run.jsonl", names)

        with self.assertRaises(RuntimeError):
            E.finish(self.ev, self.user, "0" * 16)
        self.assertTrue(self.ev.exists())
        E.finish(self.ev, self.user, digest[:16])
        staged = sorted(p.name for p in (self.tmp / "answers").iterdir())
        self.assertEqual(staged, sorted([f"{n}.md" for n in E.STUDY_ORDER] + ["SHA256SUMS"]))
        self.assertEqual((self.tmp / "answers" / "openai-study-05.md").read_text(), "answer openai-study-05\n")
        self.assertFalse(self.ev.exists())
        self.assertFalse((self.tmp / "out").exists())

    def test_token_like_text_stops_package(self):
        E.teardown(self.ev, self.user, {"collector_uid": 998})
        (self.ev / "signin-claude-study-01-claude-login-abc123.log").write_text('"access_token": "x"')
        with self.assertRaises(RuntimeError):
            E.package(self.ev, self.user)
        self.assertFalse((self.tmp / "out").exists())

    def test_teardown_refuses_a_mismatched_account_and_leftovers(self):
        with self.assertRaises(RuntimeError):
            E.teardown(self.ev, self.user, {"collector_uid": 997})
        self.assertTrue((self.root / "slots" / "claude-study-01").exists())
        with patch.object(E, "owned_by", return_value=["/etc/somewhere"]), self.assertRaises(RuntimeError):
            E.teardown(self.ev, self.user, {"collector_uid": 998})
        self.assertEqual(self.deleted, [])


if __name__ == "__main__":
    unittest.main()
