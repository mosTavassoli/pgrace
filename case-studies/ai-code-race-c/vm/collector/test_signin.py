"""Host-testable validation and safety checks for signin.py."""

from contextlib import ExitStack
import importlib.util
import io
from pathlib import Path, PurePosixPath
import sys
import types
import unittest
from unittest.mock import patch


def load_signin():
    # signin.py targets Linux; stub only the modules its import needs.
    stubs = {name: types.ModuleType(name) for name in ("pty", "pwd", "grp", "termios", "tty", "fcntl")}
    stubs["pwd"].getpwnam = lambda name: types.SimpleNamespace(pw_gid=999)
    guard = types.ModuleType("guest_guard")
    guard.STAGE, guard.ENV = None, {}

    def need(ok, message):
        if not ok:
            raise RuntimeError(message)

    guard.need = need
    stubs["guest_guard"] = guard
    saved = {name: sys.modules.get(name) for name in stubs}
    sys.modules.update(stubs)
    try:
        spec = importlib.util.spec_from_file_location("signin_under_test", Path(__file__).with_name("signin.py"))
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        return module
    finally:
        for name, old in saved.items():
            if old is None:
                sys.modules.pop(name, None)
            else:
                sys.modules[name] = old


S = load_signin()


PKCE = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"
CLAUDE_SHORT = "https://claude.ai/oauth/authorize?z-" + PKCE
Q = f"response_type=code&client_id=app_123&code_challenge={PKCE}&code_challenge_method=S256&state=st4te_value"
CLAUDE_REDIRECT = "redirect_uri=https%3A%2F%2Fplatform.claude.com%2Foauth%2Fcode%2Fcallback"
OPENAI_REDIRECT = "redirect_uri=http%3A%2F%2F127.0.0.1%3A41234%2Fauth%2Fcallback"
# Shapes as built by the pinned clients (Claude Code 2.1.330 UTs(); OpenCode v2.3.2 authorizeURL()).
CLAUDE = f"https://claude.com/cai/oauth/authorize?code=true&{Q}&{CLAUDE_REDIRECT}&scope=user%3Ainference"
OPENAI = (f"https://auth.openai.com/api/accounts/authorize?{Q}&{OPENAI_REDIRECT}&agent_name_hint=OpenCode"
          "&scope=openid+profile&resource=https%3A%2F%2Fapi.openai.com%2Fv1&nonce=n0nce")


class LinkTest(unittest.TestCase):
    def test_accepts_the_pinned_clients_real_link_shapes(self):
        self.assertTrue(S.approved_link("claude-login", CLAUDE))
        self.assertTrue(S.approved_link("openai-login", OPENAI))
        # Printed by the real Claude Code 2.1.330 in the WSL test bed (token shape, not a real token).
        self.assertTrue(S.approved_link("claude-login", CLAUDE_SHORT))

    def test_short_claude_link_is_exact(self):
        for url in (CLAUDE_SHORT + "&x=1",
                    CLAUDE_SHORT[:-1],
                    CLAUDE_SHORT + "A",
                    CLAUDE_SHORT.replace("?z-", "?"),
                    CLAUDE_SHORT.replace("?z-", "?x-"),
                    CLAUDE_SHORT.replace("claude.ai/", "claude.ai.example.com/"),
                    CLAUDE_SHORT + "#frag",
                    CLAUDE_SHORT.replace("https://", "http://")):
            with self.subTest(url=url):
                self.assertFalse(S.approved_link("claude-login", url))
        self.assertFalse(S.approved_link("openai-login", CLAUDE_SHORT))

    def test_rejects_console_login_localhost_redirect_and_other_origins(self):
        for step, url in (
            # Claude Console (API) login and the automatic localhost redirect are never offered.
            ("claude-login", CLAUDE.replace("https://claude.com/cai/", "https://platform.claude.com/")),
            ("claude-login", CLAUDE.replace(CLAUDE_REDIRECT, "redirect_uri=http%3A%2F%2Flocalhost%3A5555%2Fcallback")),
            ("claude-login", CLAUDE.replace("claude.com", "claude.com.evil.com", 1)),
            ("claude-login", CLAUDE.replace("https://", "http://", 1)),
            ("claude-login", CLAUDE.replace("https://claude.com", "https://user@claude.com", 1)),
            ("claude-login", CLAUDE.replace("https://claude.com", "https://claude.com:443", 1)),
            ("claude-login", CLAUDE.replace("https://claude.com", "https://claude.com:abc", 1)),
            ("claude-login", CLAUDE.replace("/cai/oauth/authorize", "/oauth/authorize")),
            ("openai-login", OPENAI.replace("/api/accounts/authorize", "/oauth/authorize")),
            ("openai-login", OPENAI.replace("auth.openai.com", "auth.openai.com:8443", 1)),
            ("openai-login", OPENAI.replace(OPENAI_REDIRECT, "redirect_uri=https%3A%2F%2Fevil.com%2Fauth%2Fcallback")),
            ("openai-login", CLAUDE),
            ("claude-login", OPENAI),
            ("claude-connect", CLAUDE),
        ):
            with self.subTest(url=url):
                self.assertFalse(S.approved_link(step, url))

    def test_rejects_missing_empty_or_duplicate_pkce_parameters(self):
        base = f"https://auth.openai.com/api/accounts/authorize?{OPENAI_REDIRECT}&"
        for query in (
            Q.replace(f"code_challenge={PKCE}&", ""),
            Q.replace(PKCE, ""),
            Q.replace(PKCE, "short"),
            Q.replace("S256", "plain"),
            Q.replace("client_id=app_123", "client_id="),
            Q + "&client_id=other",
            Q + f"&code_challenge={PKCE}",
            Q.replace("response_type=code", "response_type=token"),
        ):
            with self.subTest(query=query):
                self.assertFalse(S.approved_link("openai-login", base + query))


class ReplyTest(unittest.TestCase):
    def test_accepts_expected_shapes(self):
        self.assertTrue(S.valid_reply("claude-login", "AbCdEfGhIjKlMnOpQrSt_-12#StAtE_value-123"))
        self.assertTrue(S.valid_reply("openai-login", "http://127.0.0.1:41234/auth/callback?code=ac_1&state=st"))

    def test_rejects_everything_else(self):
        for step, text in (
            ("claude-login", "short"),
            ("claude-login", "abc;rm -rf /#xxxxxxxxxx"),
            ("claude-login", "http://127.0.0.1:1/auth/callback?code=a&state=b"),
            ("openai-login", "http://evil.com/auth/callback?code=a&state=b"),
            ("openai-login", "https://127.0.0.1/auth/callback?code=a&state=b"),
            ("openai-login", "http://127.0.0.1:1/auth/callback?code=a"),
            ("openai-login", "http://127.0.0.1:1/auth/callback?code=a&code=b&state=s"),
            ("claude-connect", "AbCdEfGhIjKlMnOpQrSt"),
        ):
            with self.subTest(text=text):
                self.assertFalse(S.valid_reply(step, text))


class MailboxTest(unittest.TestCase):
    def test_waiting_page_only_refreshes_manually(self):
        body = S.mailbox_page({"urls": [], "status": "Starting", "sent": 0}).decode()
        self.assertIn('<a href="">refresh this page</a>', body)
        self.assertIn('<form method=post>', body)
        self.assertNotIn("http-equiv", body.lower())
        self.assertNotIn("<script", body.lower())


class NetworkPreflightTest(unittest.TestCase):
    def test_wrong_network_leaves_slot_unused(self):
        for mode, name, test_online in (
            ("claude-login", "claude-test", True),
            ("claude-connect", "claude-test", True),
            ("openai-login", "openai-test", True),
            ("claude-practice", "claude-test", True),
            ("openai-bait", "openai-test", True),
            ("dry-run", "dryrun-test", False),
        ):
            initial_done = {"claude-connect": ["claude-login"], "claude-practice": ["claude-login", "claude-connect"],
                            "openai-bait": ["openai-login", "openai-practice"]}.get(mode, [])
            state = {"done": initial_done.copy()}
            with self.subTest(mode=mode), ExitStack() as stack:
                def mock(obj, attr, **kwargs):
                    return stack.enter_context(patch.object(obj, attr, create=True, **kwargs))

                mock(S.sys, "argv", new=["signin.py", mode, "/evidence", name])
                mock(S.os, "geteuid", return_value=0)
                mock(S.os, "open", return_value=123)
                mock(S.os, "O_NOFOLLOW", new=0)
                mock(S.os, "fchown")
                mock(S.os, "fdopen", return_value=io.StringIO())
                mock(S.pwd, "getpwnam", return_value=types.SimpleNamespace(pw_uid=999, pw_gid=999))
                for attr in ("trusted_stage", "runner_ranges", "require_prepared", "verify", "boot_id"):
                    mock(S.guard, attr)
                mock(S.guard, "evidence_location", return_value=(PurePosixPath("/evidence"), None))
                for attr in ("check_tools", "check_slot", "acquire_lock"):
                    mock(S, attr)
                mock(S, "next_step", return_value=state)
                network = mock(S if test_online else S.guard, "online" if test_online else "disconnected",
                               side_effect=RuntimeError("wrong network state"))
                persist = mock(S, "write_state")
                unseal = mock(S, "unseal")
                with self.assertRaisesRegex(RuntimeError, "wrong network state"):
                    S.main()
                network.assert_called_once_with()
                persist.assert_not_called()
                unseal.assert_not_called()
                self.assertEqual(state, {"done": initial_done})


class PracticeOrderTest(unittest.TestCase):
    def test_practice_follows_sign_in_and_bait_follows_practice(self):
        self.assertEqual(S.progression("claude-02"),
                         ("claude-login", "claude-connect", "claude-practice", "claude-bait", "claude-attach"))
        self.assertEqual(S.progression("openai-03"), ("openai-login", "openai-practice", "openai-bait", "openai-attach"))
        self.assertTrue(set(S.PRACTICE) <= S.USES_SERVER)
        for mode in S.PRACTICE:
            self.assertNotIn("claude.ai", S.HOSTS[mode])  # model traffic and token refresh only

    def test_study_slots_only_sign_in_and_send_the_study_message(self):
        self.assertEqual(S.progression("claude-study-01"), ("claude-login", "claude-connect", "claude-study"))
        self.assertEqual(S.progression("openai-study-05"), ("openai-login", "openai-study"))
        self.assertEqual(S.STUDY_ORDER[:3], ("claude-study-01", "openai-study-01", "claude-study-02"))
        self.assertEqual(len(S.STUDY_ORDER), 10)
        for name in S.STUDY_ORDER:
            self.assertIsNotNone(S.NAME.fullmatch(name))
        # Practice slots can never send the study message, and study slots never send practice messages.
        self.assertNotIn("claude-study", S.progression("claude-02"))
        self.assertNotIn("claude-practice", S.progression("claude-study-01"))


class C6Test(unittest.TestCase):
    def test_dns_check_is_an_exact_port(self):
        chain = "tcp dport 53412 ct direction original accept\ntcp sport 53412 ct direction reply accept"
        self.assertIsNone(__import__("re").search(r"\bdport 53\b", chain))
        self.assertIsNotNone(__import__("re").search(r"\bdport 53\b", "udp dport 53 accept"))

    def release(self, state, log_text, outs):
        import tempfile
        with tempfile.TemporaryDirectory() as tmp:
            ev = Path(tmp)
            (ev / "signin-openai-study-05-openai-study-ab12cd.log").write_text(log_text, encoding="utf-8")
            saved = {}
            with patch.object(S, "read_state", return_value=state), \
                    patch.object(S, "write_state", side_effect=lambda n, d: saved.update(d)), \
                    patch.object(S, "open_dir", return_value=0), patch.object(S.os, "close"), \
                    patch.object(S.os, "listdir", side_effect=lambda fd: outs if fd == 0 else []), \
                    patch.object(S.guard, "boot_id", create=True, return_value="b"), patch("builtins.print"):
                S.release_unsent(ev, "openai-study-05", Path("/slot"), io.StringIO())
            return saved

    NEVER_STARTED = "mode=openai-study slot=openai-study-05 boot=b\nslot phase: 6 destinations\n" \
                    "cleanup problems: none; step exit None\n"

    def test_releases_only_a_step_that_never_started(self):
        state = {"kind": "openai", "done": ["openai-login", "openai-study"], "failed": "openai-study"}
        saved = self.release(dict(state, done=list(state["done"])), self.NEVER_STARTED, [])
        self.assertEqual(saved["done"], ["openai-login"])
        self.assertNotIn("failed", saved)
        self.assertEqual(saved["released"][0]["step"], "openai-study")

    def test_refuses_when_the_unit_started_or_evidence_exists(self):
        state = {"kind": "openai", "done": ["openai-login", "openai-study"], "failed": "openai-study"}
        started = self.NEVER_STARTED + "openai-study: unit start at 2026-12-20T07:30:00+00:00\n"
        for text, outs, st in ((started, [], state), (self.NEVER_STARTED.replace("none", "x"), [], state),
                               (self.NEVER_STARTED, [], dict(state, **{"verdict_openai-study": "STOP"})),
                               (self.NEVER_STARTED, [], {"kind": "openai", "done": ["openai-login"]}),
                               (self.NEVER_STARTED, ["out-openai-study-1a2b"], state)):  # output dir not empty
            with self.subTest(text=text[-40:], st=st), self.assertRaises(RuntimeError):
                self.release(dict(st, done=list(st["done"])), text, outs)


class StudyGateTest(unittest.TestCase):
    CLAUDE_DONE = ["claude-login", "claude-connect", "claude-practice", "claude-bait", "claude-attach"]
    OPENAI_DONE = ["openai-login", "openai-practice", "openai-bait", "openai-attach"]
    ATTACHED = {"claude-02": {"kind": "claude", "done": CLAUDE_DONE, "verdict_claude-attach": "PASS"},
                "openai-03": {"kind": "openai", "done": OPENAI_DONE, "verdict_openai-attach": "PASS"}}
    DONE = {"kind": "claude", "done": ["claude-login", "claude-connect", "claude-study"],
            "verdict_claude-study": "COLLECTED"}

    def gate(self, name, states):
        with patch.object(S, "STATE", PurePosixPath("/state")), \
                patch.object(S.os.path, "lexists", side_effect=lambda p: PurePosixPath(str(p)).stem in states), \
                patch.object(S, "read_state", side_effect=lambda n: states[n]), patch("builtins.print"):
            S.study_gate(name)

    def test_first_slot_needs_both_complete_attach_checks(self):
        self.gate("claude-study-01", self.ATTACHED)
        for missing in ("claude-02", "openai-03"):
            states = {k: v for k, v in self.ATTACHED.items() if k != missing}
            with self.subTest(missing=missing), self.assertRaisesRegex(RuntimeError, "attach check"):
                self.gate("claude-study-01", states)
        for bad in ({"verdict_openai-attach": "STOP"}, {"done": []}, {"failed": "openai-attach"}):
            states = dict(self.ATTACHED, **{"openai-03": dict(self.ATTACHED["openai-03"], **bad)})
            with self.subTest(bad=bad), self.assertRaisesRegex(RuntimeError, "attach check"):
                self.gate("claude-study-01", states)

    def test_frozen_order_explicit_verdicts_and_no_replacements(self):
        self.gate("openai-study-01", dict(self.ATTACHED, **{"claude-study-01": self.DONE}))
        excluded = dict(self.DONE, **{"verdict_claude-study": "EXCLUDE"})
        self.gate("openai-study-01", dict(self.ATTACHED, **{"claude-study-01": excluded}))
        for bad in (None, dict(self.DONE, failed="claude-study"), dict(self.DONE, **{"verdict_claude-study": "STOP"}),
                    {k: v for k, v in self.DONE.items() if k != "verdict_claude-study"},
                    dict(self.DONE, done=["claude-login", "claude-connect"])):
            states = dict(self.ATTACHED)
            if bad is not None:
                states["claude-study-01"] = bad
            with self.subTest(bad=bad), self.assertRaisesRegex(RuntimeError, "collection has stopped"):
                self.gate("openai-study-01", states)

    def test_practice_slots_are_not_gated(self):
        self.gate("claude-07", {})


@unittest.skipUnless(sys.platform.startswith("linux"), "uses Linux O_DIRECTORY/O_NOFOLLOW and os.fwalk")
class SafeCollectionTest(unittest.TestCase):
    def setUp(self):
        import tempfile
        self.tmp = tempfile.TemporaryDirectory()
        self.slot = Path(self.tmp.name) / "slot"
        (self.slot / "work" / "out-x").mkdir(parents=True)
        (self.slot / "work" / "out-x" / "run.jsonl").write_text("ok\n")
        secret = Path(self.tmp.name) / "outside"
        secret.mkdir()
        (secret / "run.jsonl").write_text("SECRET\n")
        (self.slot / "work" / "evil").symlink_to(secret)
        (self.slot / "work" / "out-x" / "link.jsonl").symlink_to(secret / "run.jsonl")
        proj = self.slot / "claude" / "projects" / "p"
        proj.mkdir(parents=True)
        (proj / "a.jsonl").write_text("line1\nline2\n")
        (proj / "b.jsonl").symlink_to(secret / "run.jsonl")
        (self.slot / "claude" / "projects" / "q").symlink_to(secret)

    def tearDown(self):
        self.tmp.cleanup()

    def test_reads_real_files_only(self):
        self.assertEqual(S.read_under(self.slot, ("work", "out-x"), "run.jsonl"), "ok\n")
        with self.assertRaises(OSError):
            S.read_under(self.slot, ("work", "evil"), "run.jsonl")  # symlinked directory
        with self.assertRaises(OSError):
            S.read_under(self.slot, ("work", "out-x"), "link.jsonl")  # symlinked file
        with self.assertRaises(RuntimeError):
            S.open_dir(self.slot, ("work", ".."))

    def test_transcripts_ignore_symlinks_and_read_from_offset(self):
        found = S.transcript_sizes(self.slot)
        self.assertEqual(found, {("p", "a.jsonl"): 12})
        self.assertEqual(S.read_transcript(self.slot, ("p", "a.jsonl"), 6), "line2\n")


class UnitCommandTest(unittest.TestCase):
    def test_literal_dollars_survive_systemd_expansion(self):
        cmd = S.unit_command("u", PurePosixPath("/s"), ["/bin/bash", "-c", 'P="$1"; echo ${#X}'])
        self.assertEqual(cmd[-1], 'P="$$1"; echo $${#X}')
        self.assertNotIn("$", "".join(p.replace("$$", "") for p in cmd))

    def test_root_inputs_are_read_only_in_the_unit(self):
        slot = PurePosixPath("/var/lib/armc-collector/slots/claude-study-01")
        cmd = S.unit_command("u", slot, ["/bin/true"], read_only=[slot / "config" / "opencode", slot / "work" / "PROMPT.txt"])
        self.assertIn(f"ReadOnlyPaths={slot}/config/opencode", cmd)
        self.assertIn(f"ReadOnlyPaths={slot}/work/PROMPT.txt", cmd)
        self.assertLess(cmd.index(f"ReadWritePaths={slot}"), cmd.index(f"ReadOnlyPaths={slot}/work/PROMPT.txt"))

    def test_online_unit_has_exact_ip_filter_and_pinned_hosts(self):
        cmd = S.unit_command("u", PurePosixPath("/s"), ["true"], hosts="/h", allow=["1.2.3.4"])
        self.assertIn("IPAddressDeny=any", cmd)
        self.assertIn("IPAddressAllow=127.0.0.1 1.2.3.4", cmd)
        self.assertIn("BindReadOnlyPaths=/h:/etc/hosts", cmd)
        self.assertNotIn("PrivateNetwork=yes", cmd)
        self.assertIn("InaccessiblePaths=/run", cmd)

    def test_offline_unit_is_private_network(self):
        self.assertIn("PrivateNetwork=yes", S.unit_command("u", PurePosixPath("/s"), ["true"]))


if __name__ == "__main__":
    unittest.main()
