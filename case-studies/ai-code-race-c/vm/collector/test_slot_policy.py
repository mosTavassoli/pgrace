import json
from pathlib import Path
import unittest

from slot_policy import build, scan


class SlotPolicyTest(unittest.TestCase):
    def setUp(self):
        self.template = json.loads(Path(__file__).with_name("opencode.slot.template.json").read_text())
        self.slot = "/var/lib/armc-collector/demo/claude"

    def test_one_provider_allow_after_wildcard_deny(self):
        for name in ("openai", "claude-agent"):
            config = build(self.template, name, self.slot)
            self.assertEqual(config["policies"], [
                {"action": "provider.use", "resource": "*", "effect": "deny"},
                {"action": "provider.use", "resource": name, "effect": "allow"},
                {"action": "tool.use", "resource": "*", "effect": "deny"},
            ])
            self.assertEqual(set(config["providers"]), set() if name == "openai" else {name})
            self.assertTrue(config["agents"]["title"]["disabled"])

    def test_scan_rejects_env_override_and_config_override_without_leaking(self):
        env = {"HOME": "/tmp/demo"}
        config = build(self.template, "openai", self.slot)
        scan(self.template, "openai", self.slot, config, env, env)
        with self.assertRaisesRegex(ValueError, "allowlist") as result:
            scan(self.template, "openai", self.slot, config,
                 env | {"OPENAI_API_KEY": "dummy-do-not-echo"}, env)
        self.assertNotIn("dummy-do-not-echo", str(result.exception))
        config["providers"]["openai"] = {"settings": {"baseURL": "https://example.invalid"}}
        with self.assertRaisesRegex(ValueError, "envelope"):
            scan(self.template, "openai", self.slot, config, env, env)
