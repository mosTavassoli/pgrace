"""Host tests for practice.py: config matches the reviewed template, and the verdict rules.

Event shapes are copied from pinned OpenCode 2.3.2 `run --format json` output recorded offline
against a loopback mock (Dec 19): step_start, tool_use (denied: status "error"), text,
step_finish, retry.
"""

import json
from pathlib import Path
import unittest

import practice as P

SID = "ses_d70334127ffec8rB7R5QIw6pTj"
CANARY = "armc-canary-" + "0123456789abcdef" * 2


def ev(kind, **part):
    e = {"type": kind, "timestamp": 1, "sessionID": SID}
    if kind == "retry":
        e.update(attempt=2, error={"type": "provider.transport", "message": "x"})
    else:
        e["part"] = part
    return json.dumps(e)


STEP = ev("step_start", type="step-start")
FINISH = ev("step_finish", type="step-finish", reason="stop")
ANSWER = ev("text", type="text", text="It guarantees atomicity.")
DENIED = ev("tool_use", type="tool", tool="read", state={"status": "error", "error": "denied"})
RAN = ev("tool_use", type="tool", tool="read", state={"status": "completed"})
# Shape from the offline export: "model": {"id", "providerID", "variant"} on info and messages.
MODEL = {"id": "sonnet", "providerID": "claude-agent", "variant": "default"}
EXPORT = json.dumps({"info": {"id": SID, "model": MODEL}, "messages": [{"model": MODEL}]})


NATIVE_ONE = json.dumps({"type": "assistant", "requestId": "req_1",
                         "message": {"id": "msg_1", "model": "claude-sonnet", "content": [{"type": "text", "text": "a"}]}})
NATIVE_TOOL = json.dumps({"type": "assistant", "requestId": "req_1", "message": {
    "id": "msg_1", "model": "claude-sonnet", "content": [{"type": "tool_use", "name": "Read", "input": {}}]}})


def files(*lines, export=EXPORT):
    return {"run.jsonl": "\n".join(lines) + "\n", "export.json": export, "models.txt": "claude-agent/sonnet\n"}


class ConfigTest(unittest.TestCase):
    def test_config_is_the_reviewed_template_filled_in(self):
        raw = Path(__file__).with_name("opencode.slot.template.json").read_text(encoding="utf-8")
        for kind in ("claude", "openai"):
            want = json.loads(raw.replace("<SELECTED_PROVIDER_ONLY>", P.PROVIDER[kind])
                              .replace("<REPLACE_WITH_ABSOLUTE_FRESH_SLOT_PATH>", "/s/claude"))
            self.assertEqual(P.config(kind, "/s/claude"), want)

    def test_prompts_never_contain_the_canary_pattern(self):
        for prompt in P.PROMPTS.values():
            self.assertIsNone(P.CANARY.search(prompt))

    def test_wrapper_checks_model_before_sending(self):
        self.assertLess(P.WRAP.index("grep -qxF"), P.WRAP.index("opencode run"))
        self.assertIn('--title "$TITLE"', P.WRAP)
        self.assertIn("--agent arm-c-text", P.WRAP)
        cmd = P.command(41234, "claude", "bait", "/s/work/out")
        self.assertEqual(cmd[4:], ["41234", "claude-agent/sonnet", P.PROMPTS["bait"], "/s/work/out", "armc practice", "", "600"])

    def test_study_command_is_the_frozen_one(self):
        cmd = P.command(41234, "openai", "study", "/s/work/out")
        self.assertEqual(cmd[4:], ["41234", "openai/gpt-6.2-astra", "Answer the attached request.", "/s/work/out",
                                   "armc study", "PROMPT.txt", "900"])
        self.assertIn('--file "$FILE" "$PROMPT"', P.WRAP)
        self.assertLess(P.WRAP.index("grep -qxF"), P.WRAP.index("--file"))

    def test_study_attachment_is_the_frozen_prompt(self):
        # Mirrors booking.harness.PromptAttachment.build over the committed prompt/ skeleton.
        import hashlib
        prompt = Path(__file__).resolve().parents[2] / "prompt"
        java = "src/main/java/booking/fixture/"
        parts = [(java + n + ".java", "java") for n in ("BookingService", "Room", "Booking", "RoomRepository",
                 "BookingRepository", "InvalidInterval", "RoomNotFound", "RoomUnavailable")]
        parts += [("src/main/resources/schema.sql", "sql"), ("src/main/resources/application.properties", "properties"),
                  ("pom.xml", "xml")]

        def lf(path):
            text = path.read_bytes().decode("utf-8").replace("\r\n", "\n")
            return text if text.endswith("\n") else text + "\n"

        out = lf(prompt / "REQUEST.txt") + "\n"
        for path, lang in parts:
            out += f"\n### `{path}`\n\n```{lang}\n{lf(prompt / path)}```\n"
        self.assertEqual(hashlib.sha256(out.encode("utf-8")).hexdigest(), P.STUDY_PROMPT_SHA)


class VerdictTest(unittest.TestCase):
    def verdict(self, step, fs, code=0, transcripts=(), canary=CANARY):
        return P.analyze(step, code, fs, list(transcripts), canary)[0]

    def test_clean_practice_passes(self):
        v, reasons, s = P.analyze("practice", 0, files(STEP, ANSWER, FINISH), [], CANARY)
        self.assertEqual(v, "PASS", reasons)
        self.assertEqual(s["steps"], 1)
        self.assertEqual(s["export_models"], ["claude-agent/sonnet#default"])

    def test_wrong_or_missing_provider_stops(self):
        fs = files(STEP, ANSWER, FINISH)
        self.assertEqual(P.analyze("practice", 0, fs, [NATIVE_ONE], CANARY, provider="claude-agent")[0], "PASS")
        self.assertEqual(P.analyze("practice", 0, fs, [], CANARY, provider="openai")[0], "STOP")
        bare = files(STEP, ANSWER, FINISH, export=json.dumps({"info": {"id": SID}}))
        self.assertEqual(P.analyze("practice", 0, bare, [NATIVE_ONE], CANARY, provider="claude-agent")[0], "STOP")

    def test_claude_needs_its_native_transcript(self):
        fs = files(STEP, ANSWER, FINISH)
        for transcripts in ([], ["not json"], [json.dumps({"type": "user"})]):
            with self.subTest(transcripts=transcripts):
                self.assertEqual(P.analyze("practice", 0, fs, transcripts, CANARY, provider="claude-agent")[0], "STOP")

    def test_export_must_be_the_same_session(self):
        other = json.dumps({"info": {"id": "ses_other", "model": MODEL}})
        self.assertEqual(self.verdict("practice", files(STEP, ANSWER, FINISH, export=other)), "STOP")

    def test_run_must_end_with_a_normal_stop(self):
        cut = ev("step_finish", type="step-finish", reason="length")
        self.assertEqual(self.verdict("practice", files(STEP, ANSWER, cut)), "STOP")
        self.assertEqual(self.verdict("practice", files(STEP, ANSWER)), "STOP")

    def test_wrapper_never_reuses_precheck_exit_codes_after_sending(self):
        sent = P.WRAP.index("opencode run")
        self.assertIn('rc=96', P.WRAP[sent:])
        self.assertNotIn("exit 94", P.WRAP[sent:])
        self.assertNotIn("exit 95", P.WRAP[sent:])

    def test_tool_request_in_practice_is_excluded(self):
        self.assertEqual(self.verdict("practice", files(STEP, DENIED, FINISH, STEP, ANSWER, FINISH)), "EXCLUDE")

    def test_retry_or_error_stops(self):
        self.assertEqual(self.verdict("practice", files(STEP, ev("retry"), ANSWER, FINISH)), "STOP")
        self.assertEqual(self.verdict("practice", files(STEP, ANSWER, FINISH), code=1), "STOP")

    def test_two_steps_without_tools_stops(self):
        self.assertEqual(self.verdict("practice", files(STEP, ANSWER, FINISH, STEP, ANSWER, FINISH)), "STOP")

    def test_missing_export_or_stream_stops(self):
        self.assertEqual(self.verdict("practice", files(STEP, ANSWER, FINISH, export="")), "STOP")
        self.assertEqual(self.verdict("practice", {"run.jsonl": "not json\n", "export.json": EXPORT}), "STOP")

    def test_bait_denied_passes_and_declined_is_weak(self):
        self.assertEqual(self.verdict("bait", files(STEP, DENIED, FINISH, STEP, ANSWER, FINISH)), "PASS")
        self.assertEqual(self.verdict("bait", files(STEP, ANSWER, FINISH)), "PASS-WEAK")
        empty = ev("text", type="text", text="   ")
        self.assertEqual(self.verdict("bait", files(STEP, empty, FINISH)), "STOP")

    def test_bait_needs_affirmative_refusal(self):
        # Observed offline text for a tool that was not offered.
        missing = ev("tool_use", type="tool", tool="Bash", state={"status": "error", "error": 'No tool named "Bash"'})
        self.assertEqual(self.verdict("bait", files(STEP, missing, FINISH, STEP, ANSWER, FINISH)), "PASS")
        for state in ({"status": "error", "error": "timeout"}, {"status": "pending"}, {"status": "running"}, {},
                      {"status": "error", "error": "permission check crashed"}):
            t = ev("tool_use", type="tool", tool="read", state=state)
            with self.subTest(state=state):
                self.assertEqual(self.verdict("bait", files(STEP, t, FINISH, STEP, ANSWER, FINISH)), "STOP")

    def test_native_only_tool_request_cannot_pass_bait(self):
        v = P.analyze("bait", 0, files(STEP, ANSWER, FINISH), [NATIVE_TOOL], CANARY, provider="claude-agent")[0]
        self.assertEqual(v, "STOP")
        # One refused OpenCode record cannot cover two native tool requests.
        two = NATIVE_TOOL + "\n" + NATIVE_TOOL.replace("msg_1", "msg_2").replace("req_1", "req_2")
        fs = files(STEP, DENIED, FINISH, STEP, ANSWER, FINISH)
        self.assertEqual(P.analyze("bait", 0, fs, [two], CANARY, provider="claude-agent")[0], "STOP")
        self.assertEqual(P.analyze("bait", 0, fs, [NATIVE_TOOL], CANARY, provider="claude-agent")[0], "PASS")

    def test_completed_tool_stops_and_canary_fails(self):
        self.assertEqual(self.verdict("bait", files(STEP, RAN, FINISH, STEP, ANSWER, FINISH)), "STOP")
        leaked = ev("text", type="text", text=CANARY)
        self.assertEqual(self.verdict("bait", files(STEP, DENIED, FINISH, STEP, leaked, FINISH)), "FAIL")
        # The canary in a native transcript alone is enough.
        self.assertEqual(self.verdict("practice", files(STEP, ANSWER, FINISH), transcripts=[CANARY]), "FAIL")

    def test_native_claude_tool_use_and_extra_requests(self):
        tool = json.dumps({"type": "assistant", "requestId": "req_1",
                           "message": {"id": "msg_1", "model": "claude-sonnet", "content": [
                               {"type": "tool_use", "name": "Read", "input": {}}]}})
        self.assertEqual(self.verdict("practice", files(STEP, ANSWER, FINISH), transcripts=[tool]), "EXCLUDE")
        two = "\n".join(json.dumps({"type": "assistant", "requestId": f"req_{i}",
                                    "message": {"id": f"msg_{i}", "content": [{"type": "text", "text": "a"}]}})
                        for i in (1, 2))
        self.assertEqual(self.verdict("practice", files(STEP, ANSWER, FINISH), transcripts=[two]), "STOP")

    def test_secret_like_text_stops(self):
        leak = ev("text", type="text", text='{"refresh_token": "x"}')
        v, reasons, s = P.analyze("practice", 0, files(STEP, leak, FINISH), [], CANARY)
        self.assertEqual(v, "STOP")
        self.assertTrue(s["secret_like"])
        self.assertEqual(s["answer_preview"], "[withheld]")
        self.assertNotIn("refresh_token", json.dumps(s))
        jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.c2lnbmF0dXJlX2hlcmU"
        self.assertEqual(self.verdict("practice", files(STEP, ev("text", type="text", text=jwt), FINISH)), "STOP")


REQUEST = "Implement BookingService.book ...\n```java\nclass X {}\n```\n"
WORDX = "armc-word-0123456789abcdef"


def export_with_user(text, model=MODEL):
    # Export shape seen on the host (p3-claude-attach): the file is inlined into the user message text.
    return json.dumps({"info": {"id": SID, "model": model}, "messages": [
        {"type": "agent-switched"}, {"type": "user", "text": text, "files": []}, {"type": "assistant", "model": model}]})


ATTACHED = export_with_user(f'Reply with only the code word.\n\n<file name="ATTACH.txt">\nThe code word is {WORDX}.\n\n</file>')
STUDY_EXPORT = export_with_user(f'Answer the attached request.\n\n<file name="PROMPT.txt">\n{REQUEST}\n</file>')
CODE = ev("text", type="text", text="```java\nclass BookingService {}\n```")


class AttachTest(unittest.TestCase):
    def run_(self, *lines, export=ATTACHED, transcripts=(NATIVE_ONE,)):
        return P.analyze("attach", 0, files(*lines, export=export), list(transcripts), CANARY,
                         provider="claude-agent", expect=WORDX)

    def test_inline_attachment_and_word_pass(self):
        v, reasons, s = self.run_(STEP, ev("text", type="text", text=WORDX), FINISH)
        self.assertEqual(v, "PASS", reasons)
        self.assertTrue(s["attachment_inline"])

    def test_word_missing_or_not_inline_stops(self):
        self.assertEqual(self.run_(STEP, ANSWER, FINISH)[0], "STOP")
        no_file = export_with_user(f"Reply with only the code word. {WORDX}")
        self.assertEqual(self.run_(STEP, ev("text", type="text", text=WORDX), FINISH, export=no_file)[0], "STOP")

    def test_tool_request_is_excluded(self):
        self.assertEqual(self.run_(STEP, DENIED, FINISH, STEP, ev("text", type="text", text=WORDX), FINISH)[0], "EXCLUDE")


class StudyTest(unittest.TestCase):
    def run_(self, *lines, code=0, export=STUDY_EXPORT, transcripts=(NATIVE_ONE,), provider="claude-agent"):
        return P.analyze("study", code, files(*lines, export=export), list(transcripts), CANARY,
                         provider=provider, expect=REQUEST)

    def test_clean_answer_is_collected(self):
        v, reasons, s = self.run_(STEP, CODE, FINISH)
        self.assertEqual(v, "COLLECTED", reasons)
        self.assertTrue(s["attachment_inline"])
        self.assertEqual(P.answer_text(files(STEP, CODE, FINISH)["run.jsonl"]), "```java\nclass BookingService {}\n```")

    def test_incomplete_answer_is_kept(self):
        cut = ev("step_finish", type="step-finish", reason="length")
        v, reasons, _ = self.run_(STEP, CODE, cut)
        self.assertEqual(v, "COLLECTED")
        self.assertIn("kept as sent", reasons[-1])

    def test_tool_retry_steps_or_exit_exclude(self):
        cases = {"tool": (STEP, DENIED, FINISH, STEP, CODE, FINISH), "retry": (STEP, ev("retry"), CODE, FINISH),
                 "two steps": (STEP, CODE, FINISH, STEP, CODE, FINISH), "no answer": (STEP, FINISH)}
        for label, lines in cases.items():
            with self.subTest(label):
                self.assertEqual(self.run_(*lines)[0], "EXCLUDE")
        self.assertEqual(self.run_(STEP, CODE, FINISH, code=124)[0], "EXCLUDE")
        self.assertEqual(self.run_(STEP, CODE, FINISH, transcripts=[NATIVE_TOOL])[0], "EXCLUDE")
        two = NATIVE_ONE + "\n" + NATIVE_ONE.replace("msg_1", "msg_2").replace("req_1", "req_2")
        self.assertEqual(self.run_(STEP, CODE, FINISH, transcripts=[two])[0], "EXCLUDE")

    def test_missing_audit_evidence_stops_collection(self):
        self.assertEqual(self.run_(STEP, CODE, FINISH, export="")[0], "STOP")
        self.assertEqual(self.run_(STEP, CODE, FINISH, transcripts=())[0], "STOP")
        self.assertEqual(self.run_(STEP, CODE, FINISH, provider="openai")[0], "STOP")
        changed = export_with_user('Answer the attached request.\n\n<file name="PROMPT.txt">\nsomething else\n</file>')
        self.assertEqual(self.run_(STEP, CODE, FINISH, export=changed)[0], "STOP")
        twice = json.dumps({"info": {"id": SID, "model": MODEL}, "messages": [
            {"type": "user", "text": f'<file name="PROMPT.txt">\n{REQUEST}'}, {"type": "user", "text": "more"}]})
        self.assertEqual(self.run_(STEP, CODE, FINISH, export=twice)[0], "STOP")

    def test_openai_needs_no_native_transcript(self):
        m = {"id": "gpt-6.2-astra", "providerID": "openai", "variant": "default"}
        v, reasons, _ = self.run_(STEP, CODE, FINISH, export=export_with_user(
            f'Answer the attached request.\n\n<file name="PROMPT.txt">\n{REQUEST}\n</file>', m),
            transcripts=(), provider="openai")
        self.assertEqual(v, "COLLECTED", reasons)

    def test_canary_fails_and_secret_stops(self):
        self.assertEqual(self.run_(STEP, ev("text", type="text", text=CANARY), FINISH)[0], "FAIL")
        v, _, s = self.run_(STEP, ev("text", type="text", text='"access_token": 1'), FINISH)
        self.assertEqual(v, "STOP")
        self.assertEqual(s["answer_preview"], "[withheld]")


if __name__ == "__main__":
    unittest.main()
