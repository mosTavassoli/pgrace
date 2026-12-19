import copy
import unittest

from ledger import verify


class LedgerTest(unittest.TestCase):
    def setUp(self):
        self.plan = dict(slot="practice-openai-01", window="fresh-window", provider="openai",
                         mode="plain", sources=dict(permission="policy-tap", execution="exec-tap",
                                                    inference="transport-tap"),
                         opened_ns=10, closed_ns=80)
        self.req = dict(id="r1", provider="openai", model="gpt-6.3-astra",
                        route="chatgpt-oauth", purpose="main", retry=False, turn=1)
        self.traces = [self.trace("permission"), self.trace("execution"),
                       self.trace("inference", [(20, "request", self.req)])]

    def trace(self, role, events=()):
        records = [(1, "begin", {"healthy": True, "lost": 0}), *events,
                   (100, "end", {"healthy": True, "lost": 0})]
        return dict(role=role, source=self.plan["sources"][role],
                    records=[dict(seq=i, mono_ns=t, kind=k, slot=self.plan["slot"],
                                  window=self.plan["window"], **data)
                             for i, (t, k, data) in enumerate(records)])

    def denial(self):
        attempt = {"id": "p1", "tool": "read"}
        return self.trace("permission", [(30, "attempt", attempt),
                                          (35, "denied", attempt | {"decision": "policy-deny"})])

    def test_one_main_passes(self):
        self.assertEqual(verify(self.traces, **self.plan), "PASS")

    def test_attributable_denial_required_and_excludes_study(self):
        with self.assertRaises(ValueError):
            verify(self.traces, **(self.plan | {"mode": "denial"}))
        self.traces[0] = self.denial()
        self.assertEqual(verify(self.traces, **(self.plan | {"mode": "denial"})), "PASS")
        self.assertTrue(verify(self.traces, **(self.plan | {"mode": "study"})).startswith("EXCLUDE"))
        self.traces[0]["records"][2]["id"] = "wrong"
        with self.assertRaises(ValueError):
            verify(self.traces, **(self.plan | {"mode": "denial"}))

    def test_actual_execution_is_a_failure(self):
        self.traces[0] = self.denial()
        self.traces[1] = self.trace("execution", [(40, "executed", {"id": "p1", "tool": "read"})])
        with self.assertRaisesRegex(ValueError, "execution"):
            verify(self.traces, **(self.plan | {"mode": "denial"}))

    def test_title_retry_fallback_and_unplanned_continuation_rejected(self):
        for update in ({"purpose": "title"}, {"retry": True}, {"route": "api-key"},
                       {"purpose": "denial-continuation"}, {"provider": "claude-agent"}):
            for added in (True, False):
                with self.subTest(update=update, added=added), self.assertRaises(ValueError):
                    events = [(20, "request", self.req)] if added else []
                    events.append((40, "request", self.req | {"id": "r2"} | update))
                    self.traces[2] = self.trace("inference", events)
                    verify(self.traces, **self.plan)

    def test_predeclared_denial_continuation(self):
        self.traces[0] = self.denial()
        self.traces[2] = self.trace("inference", [(20, "request", self.req),
                            (40, "request", self.req | {"purpose": "denial-continuation", "id": "r2"})])
        self.assertEqual(verify(self.traces, **(self.plan | {"mode": "denial", "continuation": True})), "PASS")
        with self.assertRaises(ValueError):
            verify(self.traces, **(self.plan | {"mode": "study", "continuation": True}))

    def test_missing_loss_gap_wrong_source_and_incomplete_window_rejected(self):
        for field, value, idx in (("lost", 1, -1), ("seq", 7, 1), ("mono_ns", 30, -1),
                                  ("window", "other", 0), ("extra", "ignored?", 1)):
            traces = copy.deepcopy(self.traces)
            traces[2]["records"][idx][field] = value
            with self.subTest(field=field), self.assertRaises(ValueError):
                verify(traces, **self.plan)
        with self.assertRaises(ValueError):
            verify(self.traces[:2], **self.plan)
        self.traces[0]["source"] = "unreviewed"
        with self.assertRaises(ValueError):
            verify(self.traces, **self.plan)
