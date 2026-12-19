import unittest

from render_egress import render


class RenderTest(unittest.TestCase):
    def setUp(self):
        self.args = dict(
            collector="1002", runner="1001", runner_ranges=["165536-231071"],
            host_networks=["172.21.0.1", "8.8.8.8"], phase="slot",
            server_port="47311", allow=["160.79.104.10", "104.18.32.47"],
        )

    def test_scoped_transaction_and_rule_order(self):
        rules = render(**self.args)
        self.assertIn("table inet armc_collector_review", rules)
        self.assertIn("1001, 165536-231071", rules)
        self.assertIn("meta skuid 1002 jump collector_output", rules)
        self.assertIn("8.8.8.8/32", rules)
        self.assertIn("172.16.0.0/12", rules)  # includes the known Hyper-V host
        self.assertIn("tcp sport 47311 ct direction reply", rules)
        self.assertIn("ip daddr { 104.18.32.47, 160.79.104.10 } tcp dport 443 counter accept", rules)
        self.assertIn("policy accept", rules)
        self.assertNotIn("flush", rules)
        self.assertLess(rules.index("meta nfproto ipv6 counter drop"), rules.index("tcp dport"))
        self.assertLess(rules.index("ip daddr @blocked_v4 counter drop"), rules.index("dport 443"))
        self.assertLess(rules.index("fib daddr type local"), rules.index("dport 443"))

    def test_no_dns_or_open_443(self):
        for phase, extra in (("slot", {}), ("signin", {"server_port": None})):
            with self.subTest(phase=phase):
                rules = render(**(self.args | {"phase": phase} | extra))
                self.assertNotIn("dport 53", rules)
                self.assertNotIn("9.9.9.9", rules)
                self.assertNotIn("meta nfproto ipv4 tcp dport 443", rules)

    def test_reject_incomplete_or_unsafe_inputs(self):
        for overrides in (
            {"collector": "0"}, {"collector": "1001"},
            {"collector": "1002 jump anything"},
            {"runner_ranges": []}, {"runner_ranges": ["1000-1100"]},
            {"runner_ranges": ["165536-231071", "220000-260000"]},
            {"host_networks": ["9.9.9.9"]}, {"host_networks": ["::1"]}, {"host_networks": []},
            {"host_networks": ["0.0.0.0/0"]}, {"server_port": "53"},
            {"phase": "closed"}, {"callback": "4444"},
            {"server_port": None}, {"phase": "invented"},
            {"allow": None}, {"allow": []}, {"allow": ["8.8.8.8"]}, {"allow": ["10.0.0.5"]},
            {"allow": ["172.21.0.1"]}, {"allow": ["9.9.9.9"]}, {"allow": ["127.0.0.1"]},
            {"allow": ["0.0.0.0/0"]}, {"allow": ["1.1.1.1 } accept"]},
            {"allow": [f"1.1.1.{i}" for i in range(1, 70)]},
        ):
            with self.subTest(overrides=overrides), self.assertRaises(ValueError):
                render(**(self.args | overrides))

    def test_closed_has_no_listener_or_ip_exceptions(self):
        closed = render(**(self.args | {"phase": "closed", "server_port": None, "allow": None}))
        self.assertNotIn("tcp dport", closed)
        self.assertNotIn("udp dport", closed)
        self.assertNotIn("oifname", closed)
        self.assertIn("meta skuid @runner_ids counter drop", closed)
        with self.assertRaises(ValueError):
            render(**(self.args | {"phase": "closed", "server_port": None}))

    def test_signin_without_listener_drops_all_loopback(self):
        signin = render(**(self.args | {"phase": "signin", "server_port": None, "replace": True}))
        self.assertTrue(signin.startswith(
            "flush table inet armc_collector_review\n"
            "delete table inet armc_collector_review\n"
            "table inet armc_collector_review {\n"
        ))
        self.assertNotIn("ct direction", signin)
        self.assertIn('oifname "lo" counter drop', signin)
        self.assertNotIn("47311", signin)
        self.assertIn("meta skuid @runner_ids counter drop", signin)
        self.assertNotIn("flush ruleset", signin)

    def test_signin_with_callback_is_scoped(self):
        signin = render(**(self.args | {"phase": "signin", "server_port": None, "callback": "4444"}))
        self.assertIn("tcp dport 4444 ct direction original", signin)


if __name__ == "__main__":
    unittest.main()
