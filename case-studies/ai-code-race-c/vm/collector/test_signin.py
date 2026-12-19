"""Host-testable parts of signin.py: link and reply validation, and systemd $-escaping."""

import importlib.util
from pathlib import Path, PurePosixPath
import sys
import types
import unittest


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
Q = f"response_type=code&client_id=app_123&code_challenge={PKCE}&code_challenge_method=S256&state=st4te_value"


class LinkTest(unittest.TestCase):
    def test_accepts_exact_provider_authorize_links(self):
        for step, url in (
            ("claude-login", f"https://claude.ai/oauth/authorize?code=true&{Q}"),
            ("claude-login", f"https://claude.com/cai/oauth/authorize?{Q}&scope=user%3Ainference"),
            ("openai-login", f"https://auth.openai.com/oauth/authorize?{Q}&redirect_uri=http%3A%2F%2F127.0.0.1"),
        ):
            with self.subTest(url=url):
                self.assertTrue(S.approved_link(step, url))

    def test_rejects_other_origins_schemes_ports_userinfo_and_steps(self):
        for step, url in (
            ("claude-login", f"https://claude.ai.evil.com/oauth/authorize?{Q}"),
            ("claude-login", f"http://claude.ai/oauth/authorize?{Q}"),
            ("claude-login", f"https://claude.ai/login?{Q}"),
            ("claude-login", f"https://user@claude.ai/oauth/authorize?{Q}"),
            ("claude-login", f"https://claude.ai:443/oauth/authorize?{Q}"),
            ("claude-login", f"https://claude.ai:abc/oauth/authorize?{Q}"),
            ("openai-login", f"https://claude.ai/oauth/authorize?{Q}"),
            ("openai-login", f"https://auth.openai.com:8443/oauth/authorize?{Q}"),
            ("claude-connect", f"https://claude.ai/oauth/authorize?{Q}"),
        ):
            with self.subTest(url=url):
                self.assertFalse(S.approved_link(step, url))

    def test_rejects_missing_empty_or_duplicate_pkce_parameters(self):
        base = "https://auth.openai.com/oauth/authorize?"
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


class UnitCommandTest(unittest.TestCase):
    def test_literal_dollars_survive_systemd_expansion(self):
        cmd = S.unit_command("u", PurePosixPath("/s"), ["/bin/bash", "-c", 'P="$1"; echo ${#X}'])
        self.assertEqual(cmd[-1], 'P="$$1"; echo $${#X}')
        self.assertNotIn("$", "".join(p.replace("$$", "") for p in cmd))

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
