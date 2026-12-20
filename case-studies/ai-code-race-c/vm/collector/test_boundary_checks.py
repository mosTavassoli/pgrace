import errno
import json
import subprocess
import sys
import unittest
from unittest.mock import patch

from boundary_checks import (classify_denial, dvd_mount_targets, new_marker, receipt, require_absent_table,
                             run_with_private_stdio, transition, validate_connect_probe, verify_marker)


class NftInventoryTest(unittest.TestCase):
    meta = {"metainfo": {"json_schema_version": 1}}

    def check(self, rows, status=0, stderr=""):
        require_absent_table(status, json.dumps({"nftables": rows}), stderr, "inet", "armc_collector_review")

    def test_successful_inventory_with_no_owned_table(self):
        self.check([self.meta])
        self.check([self.meta, {"table": {"family": "inet", "name": "other"}}])

    def test_lookup_failure_is_never_absence(self):
        for status, stderr in ((1, ""), (0, "netlink error"), (127, "nft missing")):
            with self.subTest(status=status, stderr=stderr), self.assertRaises(ValueError):
                self.check([self.meta], status, stderr)

    def test_owned_table_and_malformed_inventory_stop(self):
        for rows in ([self.meta, {"table": {"family": "inet", "name": "armc_collector_review"}}],
                     [], [{"table": {"family": "inet", "name": "other"}}],
                     [self.meta, {"table": {"name": "other"}}], [self.meta, {"chain": {}}]):
            with self.subTest(rows=rows), self.assertRaises(ValueError):
                self.check(rows)
        with self.assertRaises(ValueError):
            require_absent_table(0, "", "", "inet", "armc_collector_review")


class DvdMountTest(unittest.TestCase):
    root = {"source": "/dev/sda1", "target": "/", "maj:min": "8:1"}

    def test_device_alias_and_automount_still_count(self):
        mounts = [self.root, {"source": "/dev/sr0", "target": "/mnt/dvd", "maj:min": "11:0"},
                  {"source": "/dev/disk/by-id/dvd[/]", "target": "/media/mos/test disc", "maj:min": "11:0"}]
        self.assertEqual(dvd_mount_targets(json.dumps({"filesystems": mounts}), "/dev/sr0", "11:0"),
                         ["/mnt/dvd", "/media/mos/test disc"])
        self.assertEqual(dvd_mount_targets(json.dumps({"filesystems": mounts[::2]}), "/dev/sr0", "11:0"),
                         ["/media/mos/test disc"])

    def test_absence_requires_valid_inventory(self):
        self.assertEqual(dvd_mount_targets(json.dumps({"filesystems": [self.root]}), "/dev/sr0", "11:0"), [])
        for invalid in ("", '{"filesystems":[]}', '{"filesystems":[{"target":"/"}]}'):
            with self.subTest(invalid=invalid), self.assertRaises(ValueError):
                dvd_mount_targets(invalid, "/dev/sr0", "11:0")


class PrivateStdioTest(unittest.TestCase):
    def test_child_gets_eof_and_separate_captured_streams(self):
        result = run_with_private_stdio([sys.executable, "-B", "-c",
            "import sys; assert sys.stdin.buffer.read() == b''; "
            "sys.stdout.buffer.write(b'child-stdout'); sys.stderr.buffer.write(b'child-stderr')"],
            env=None, timeout=5)
        self.assertEqual((result.returncode, result.stdout, result.stderr), (0, b"child-stdout", b"child-stderr"))

    def test_no_operator_descriptors_are_forwarded(self):
        with patch("boundary_checks.subprocess.run") as run:
            run_with_private_stdio(["systemd-run", "--pipe"], env={}, timeout=5)
            run.assert_called_once_with(["systemd-run", "--pipe"], env={}, timeout=5, check=False,
                                        close_fds=True, stdin=subprocess.DEVNULL,
                                        stdout=subprocess.PIPE, stderr=subprocess.PIPE)


class ConnectProbeTest(unittest.TestCase):
    expected = dict(cgroup="/user.slice/user-1001.slice/armc-runner-probe-test.service",
                    netns_inode=4026531840, family="AF_INET", host="127.0.0.1", port=8080)

    def evidence(self, **overrides):
        return json.dumps(dict(self.expected, uid=0, euid=0, connect_errno=errno.EPERM) | overrides)

    def validate(self, status, stdout, stderr="", *, expect_denial=True):
        return validate_connect_probe(status, stdout, stderr, expect_denial=expect_denial, **self.expected)

    def test_structured_eperm_and_positive_control(self):
        self.assertEqual(self.validate(0, self.evidence() + "\n")["connect_errno"], errno.EPERM)
        self.assertEqual(self.validate(0, self.evidence(connect_errno=0), expect_denial=False)["connect_errno"], 0)

    def test_exit_one_without_result_is_not_eperm(self):
        with self.assertRaisesRegex(ValueError, "exit 1"):
            self.validate(1, "")
        with self.assertRaisesRegex(ValueError, "exit 1"):
            self.validate(1, self.evidence())

    def test_rejects_bad_fields_and_non_denials(self):
        for entry in ({"uid": 1001}, {"euid": 1001}, {"uid": False}, {"cgroup": "/other.slice"},
                      {"netns_inode": 1}, {"family": "AF_INET6"}, {"host": "::1"}, {"port": 81},
                      {"connect_errno": 0}, {"connect_errno": errno.ECONNREFUSED}, {"connect_errno": True},
                      {"unknown": "extra"}):
            with self.subTest(entry=entry), self.assertRaises(ValueError):
                self.validate(0, self.evidence(**entry))

    def test_rejects_missing_malformed_duplicate_and_noisy_results(self):
        for stdout, stderr in (("", ""), ("not json", ""), ('{"uid":0,"uid":0}', ""),
                               ("{}", ""), (self.evidence() + "\nextra", ""), (self.evidence(), "error")):
            with self.subTest(stdout=stdout, stderr=stderr), self.assertRaises(ValueError):
                self.validate(0, stdout, stderr)


class PreparationStateTest(unittest.TestCase):
    boot = "01234567-89ab-cdef-0123-456789abcdef"

    def setUp(self):
        self.marker = new_marker(self.boot, 1001, 1002, "12:345", "a" * 32)

    def test_success_needs_snapshot_and_receipt(self):
        with self.assertRaises(ValueError):
            transition(self.marker, "success")
        marker = transition(self.marker | {"original": {"linger": "yes"}}, "success")
        verify_marker(marker, self.boot, 1001, 1002, "12:345", receipt(marker))
        with self.assertRaisesRegex(ValueError, "receipt"):
            verify_marker(marker, self.boot, 1001, 1002, "12:345", "plausible success message")

    def test_failed_or_interrupted_attempt_blocks_and_cannot_transition_again(self):
        failed = transition(self.marker, "failure", reason="bad nft inventory")
        for state in (self.marker, failed):
            with self.subTest(state=state), self.assertRaisesRegex(ValueError, "no successful"):
                verify_marker(state, self.boot, 1001, 1002, "12:345", receipt(state))
        with self.assertRaises(ValueError):
            transition(failed | {"original": {}}, "success")

    def test_reboot_role_change_and_other_evidence_stop(self):
        marker = transition(self.marker | {"original": {}}, "success")
        for boot, runner, collector, evidence in (
            ("11234567-89ab-cdef-0123-456789abcdef", 1001, 1002, "12:345"),
            (self.boot, 1003, 1002, "12:345"),
            (self.boot, 1001, 1004, "12:345"),
            (self.boot, 1001, 1002, "12:346"),
        ):
            with self.subTest(boot=boot, evidence=evidence), self.assertRaises(ValueError):
                verify_marker(marker, boot, runner, collector, evidence, receipt(marker))


class DenialClassTest(unittest.TestCase):
    def test_separate_expected_outcomes(self):
        self.assertEqual(classify_denial(errno.EACCES), "permission denied")
        self.assertEqual(classify_denial(errno.EPERM, masked=True), "permission denied")
        self.assertEqual(classify_denial(errno.ENOENT, masked=True, originally_present=True), "verified masking")
        self.assertEqual(classify_denial(errno.ENOENT, intentionally_absent=True), "intentional service absence")

    def test_unknown_absence_and_arbitrary_failures_are_not_denials(self):
        for error, context in (
            (errno.ENOENT, {}), (errno.ENOENT, {"masked": True}),
            (errno.ENOENT, {"originally_present": True}),
            (errno.ENOTDIR, {"masked": True, "originally_present": True}),
            (errno.ECONNREFUSED, {"intentionally_absent": True}),
            (errno.EACCES, {"intentionally_absent": True}),
        ):
            with self.subTest(error=error, context=context), self.assertRaises(ValueError):
                classify_denial(error, **context)
