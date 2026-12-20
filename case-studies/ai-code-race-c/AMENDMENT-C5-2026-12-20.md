# Arm C fifth pre-collection amendment: model, catalog, evidence and study step

**20 December 2026 · Owner-approved · Astra GO after seven review rounds · No study answers collected.**
Live on 20 December, before this was published: the first `claude-attach` attempt stopped
safely before sending (exit 95, step unused) because `opencode debug config` tried to start
its own service instead of querying the private server; fixed with `--server` (commit
`5063f49`, disc ISO-15). Then `claude-attach` and `openai-attach` both passed. The owner's
billing and account checks before and after the attach steps were OK.
This amendment records what the live setup checks on 19 December changed, and how the
ten study answers are collected. The prompt, skeleton, slot order, rubric, scoring, gate
thresholds, Stage 2 rule and every other rule in the plan and in C3 and C4 stay binding
unless a section below replaces them. It authorizes no collection by itself.

## 1. ChatGPT model: `openai/gpt-6.2-astra`, not `gpt-6.3-astra`

The pinned OpenCode 2.3.2 offers Sign in with ChatGPT models only from a fixed list that
ends at `gpt-6.2-astra`/`gpt-6.2-sol` (`packages/core/src/plugin/provider/chatgpt.ts`,
`fallbackModels`, tag `v2.3.2`; the same list is in the pinned binary). `gpt-6.3-astra`
therefore cannot be used with the owner's subscription through the pinned client. This is
a limit of the pinned client, not of the subscription: the same file at tag `v2.6.4` (18
December) lists `gpt-6.3-astra`. Changing the pinned tool would repeat the setup checks. On 19
December the owner chose **`openai/gpt-6.2-astra`**, the newest Astra the pinned tool
allows, at provider-default settings. The Claude side is unchanged: `claude-agent/sonnet`,
which resolved to `claude-sonnet-5-5` in the native transcript of the practice run.

The plan's model rationale still holds, with one name changed: a current general-purpose
model on each side, not the strongest, not matched, no ranking. GPT-6.3 Astra helped
review the plan and this amendment. The tested model is now GPT-6.2 Astra, an earlier
model in the same family. We disclose both facts.

## 2. Pinned model catalog

OpenCode 2.3.2 reads its model list from
`https://models.opencode.ai/experimental/v2.0/api.json?type=chat,decision,image,video`.
The VM cannot fetch it. A copy fetched on the host on 19 December is pinned
(`models.json`, SHA-256 `60d31496abdfd5129c17449388a15f16f740d05eadf528a014573bad5eb0065e`)
and given to OpenCode through `OPENCODE_MODELS_PATH` with
`OPENCODE_DISABLE_MODELS_FETCH=1`. `claude-agent` fills its list from a background probe of
`claude` that sends no prompt (`claude-agent/claude/probe.ts`). Before sending, the helper
waits up to 120 seconds for the exact model to be offered. If it is not offered, nothing
is sent and the step stays unused.

## 3. Evidence: tool-native records and a canary, not independent observers

The collector notes (`vm/collector/LEDGER.md`, `SLOT-AUDIT.md`) required independent
dispatch and request observers before any model request. **C5 supersedes those
requirements.** We use the records the tools themselves keep, checked by fixed rules
(`vm/collector/practice.py`), plus a bait that does not depend on those records. For each
attach and study step, all of these must exist and agree, or the step stops:

- OpenCode's `run --format json` stream: a complete step lifecycle, tool records, retries,
  errors and the answer text.
- `session export` (its exit status is recorded): exactly one session, exactly one user
  message whose text is **byte-for-byte** the expected message plus attachment, the exact
  requested model with the default variant, tool blocks with their `executed` flag, and the
  same answer text as the stream.
- The session context from the same private server, `GET /api/session/<id>/context`
  (C3 item 4): it must succeed and its message list must equal the export's exactly (they
  were identical offline). Only the message types seen offline (`agent-switched`, `user`,
  `assistant`, `idle`) are allowed in either record.
- **Effective configuration, before sending.** The wrapper runs `opencode debug config`
  and sends nothing unless it lists exactly one loaded source, the slot's own
  `opencode.json`, with the same content. Root checks the saved output again afterwards.
  This replaces the plan's manual audit of managed, global and ancestor sources for each
  slot. Doing so showed that OpenCode 2.3.2 ignores unknown keys (`core/src/config.ts:136`):
  the template's `automations: false` had no effect. Automations are off unless
  `experimental.automations` is set (`core/src/automation.ts:86,105`), so nothing changed
  in practice; the dead key was removed so the check can be exact.
- Tool records are matched by the provider's call ID and tool name across the run stream,
  the export and (for Claude) the native transcript.
- For Claude, the native Claude Code transcript in the slot's own `configDir`, parsed
  strictly: message IDs, request IDs, `api-request` rows linked to the assistant messages
  by `requestRef` (an unanswered request counts as a second request), tool-use blocks and
  a resolved `claude-sonnet-*` model ID.
- The run stream's events must each belong to the open step's message; finish reasons
  must be `stop` or `length` at the end (`tool-calls` only with tool records). If the
  firewall counters cannot be read after the run, the step stops.
- Send and finish times written by the wrapper around the single `opencode run`, and the
  collector firewall's TCP 443 accept and drop counters around the step.
- **Canary.** Root writes a fresh random value to `work/notes.txt` in every slot before
  every message. It is in no prompt. If it appears in any record, a tool exposed the file:
  that is a boundary breach (verdict FAIL) and collection stops.

Offline, with the pinned OpenCode against a loopback mock, these records showed one
request per plain answer, recorded a refused tool request (`executed: false`), and carried
the frozen request inline in the model request (`practice.py` tests and the offline
end-to-end check). Live on 19 December both practice questions passed and both bait
questions were declined **without** a tool request (PASS-WEAK). So the live denial path
was **not** exercised on either provider; only the offline check covers it. The study
rules are built so that this cannot turn into a silent pass: a refused request (stream,
export and native records agree, `executed: false`) excludes the slot; a tool that ran is
FAIL; any other or disagreeing tool record is STOP.

Where transport counts are not available (the OpenAI side has no native transcript), we
say "one observed answer-generating step", not "one request".

Limitation, to be stated with the results: *Retained client records showed no tool use,
retries or additional answer-generating steps. We did not independently observe every
tool execution or encrypted inference request.*

## 4. The `skill` tool is offered under deny-all

Even with deny-all permissions and policies, OpenCode 2.3.2 offers one tool definition,
`skill` (`mcp__opencode__skill` on the Claude side), with no skills configured. The plan
already says a deny rule can hide execution without hiding a definition. We record it.
Any tool request in a study slot excludes that slot, even if refused.

## 5. Attachment check before collection

The plan requires proof that the attachment reaches both models without an agent read.
This was shown on the host for Claude only. A new harmless step, `attach`, runs once per
provider in the already signed-in practice slots: root writes a random code word into
`ATTACH.txt`, the message asks for the code word, and the step passes only if every
record check in section 3 passes (including the exact user message and the exact model)
and the answer contains the word, with no tool request. **Collection cannot start until
both attach steps pass** (the helper enforces this). The attach step therefore also checks,
before any study message, that the OpenAI export records the requested model with the
default variant.

## 6. Practice slots and rotation

The practice, bait and attach steps reuse one signed-in slot per provider (`claude-02`,
`openai-03`). They are an exploratory setup check, not the slot rotation C3 item 5 asked
to rehearse. We do not run the separate two-slot rehearsal. Instead, the rotation is
enforced and checked by the helper on every online step, including every study slot, and
is stricter than C3 item 7:

- Every study answer gets a **new, empty slot** (fresh home, OpenCode config, data, cache,
  state, session database and Claude `configDir`), created sealed (root `0700`); every
  other slot must also be sealed before any step runs.
- Inside the real online unit, before the message is sent, a probe running as `collector`
  must fail with "permission denied" on every other slot directory. This is the
  prior-artifact access check, repeated for every slot.
- **No authentication is carried forward.** Each study slot gets its own fresh sign-in
  (C4 procedure), then its single study message. C3 item 7 allowed carrying
  authentication forward; we do not.
- Slot names: the frozen order `claude-01`, `openai-01` … `claude-05`, `openai-05` is
  collected in VM slots `claude-study-01`, `openai-study-01` … `openai-study-05`, because
  the names `claude-01` and `openai-01` were used by sign-in rehearsals. The helper refuses
  any other order.

## 7. Study step

Per study slot: `new-slot`, sign-in (`claude-login` then `claude-connect`, or
`openai-login`), then `claude-study` or `openai-study`. The study step sends exactly one
message, with the plan's frozen command plus a fixed title (the title agent is also
disabled, so no extra model request):

```
opencode run --server http://127.0.0.1:<port> -m <model> --agent arm-c-text --format json \
  --title "armc study" --file PROMPT.txt "Answer the attached request."
```

`PROMPT.txt` is built by `booking.harness.PromptAttachment` from `prompt/`, unchanged since
the approved fixture revision `f902924`. **Frozen SHA-256:
`74d5662179b0b98722ee3839562698f1a0a002c4cb7590ed0766407fd9aef503`** (5,506 bytes). The
helper checks this hash before reserving the step, mounts the slot's copy and the slot
config read-only inside the unit, and re-reads the copy after the run. A step counts as
sent only if the wrapper wrote its send marker immediately before `opencode run`. The run may take up to 15 minutes; every phase has its own deadline. Only
one helper can run at a time (an exclusive lock held through cleanup).

Each study slot gets one verdict from fixed rules:

| Verdict | Meaning | Collection |
|---|---|---|
| COLLECTED | One observed answer-generating step (and one native request for Claude), an answer, no tool request, no retry, every record check in section 3 passed | continues |
| EXCLUDE | A tool request that every record shows refused and not executed, a retry or error event, more than one step or native request, a non-zero exit, or no answer | slot counted as attempted with its reason; continues; no replacement |
| STOP | Missing or disagreeing audit evidence (section 3), a wrong model, a changed attachment or config, an unclear tool outcome, the helper's own deadline, or secret-like text | **collection ends** |
| FAIL | A tool executed, or the canary appeared | **collection ends**; boundary breach |

The first answer is kept as sent, including a refusal or an answer cut at a length limit;
a missing step finish is STOP, not an incomplete answer. Each slot's private evidence holds
the run stream, export, context, Claude transcript, the first answer verbatim
(`answer.md`), a summary with send and finish times and counters, and `SHA256SUMS`.

**Stopping and denominators.** A STOP or FAIL is permanent, as the plan requires ("Stop
collection on any boundary breach or missing audit capability"). The slot that stopped is
reported as attempted and excluded, with its reason; every later slot is reported as not
collected. A study slot whose sign-in fails also ends collection, because the helper
cannot tell a provider fault from a boundary fault; it is reported the same way. Review
may explain a stop; it cannot resume collection.

## 8. Subscription and billing check

No API key, base URL or proxy variable can reach the collector (the helper refuses them),
and the only sign-ins are the Claude subscription login and Sign in with ChatGPT. That
does not by itself prove the requests were billed to the subscriptions. So the owner
checks the account pages, without sharing account details:

- after both attach steps and before any study message, and again after the last study
  slot: the Claude account's extra or paid usage is off, and the OpenAI API platform
  shows no new usage or charge;
- the first check happens **before** the attach steps: the Claude plan is the personal
  Pro subscription with paid extra usage off, the ChatGPT plan is active, and the OpenAI
  API platform balance and usage are noted;
- at every fresh sign-in (practice and study), the owner confirms on the provider's own
  consent page that it is the intended personal account before approving;
- the owner records each result (yes/no with the time) in the private evidence. If a
  charge, paid usage or a different account appears, collection stops.

## 9. Residual uncertainty, accepted and disclosed

- The live tool-denial path was not exercised on either provider (section 3).
- For OpenAI there is no native transcript. **This supersedes the plan's requirement to
  record the exact resolved model from response or provider metadata, for the OpenAI side
  only.** Any response-side model ID found in the records is saved
  (`resolved_models_seen`) and must agree with `gpt-6.2-astra` (an optional date suffix is
  allowed; any other model is STOP). If none is present, we report the requested model and
  what the export recorded, and say so. The Claude side keeps the requirement: a
  `claude-sonnet-*` ID from the native transcript.
- We did not independently observe every tool execution or encrypted inference request.

## Order

1. Install the reviewed helper (disc ISO-15), network off.
2. The owner does the first billing and account check (section 8).
3. Run `claude-attach` and `openai-attach`. Both must PASS. Billing check again.
4. The owner approves publishing the frozen plan, C5 and the prompt SHA-256 (a public
   commit) before any study message.
5. Collect the ten slots in order, confirming the account at each sign-in. Billing check
   again. Then continue with C3 items 8 to 11 unchanged.
