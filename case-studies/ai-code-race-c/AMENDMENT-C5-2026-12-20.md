# Arm C fifth pre-collection amendment: model, catalog, evidence and study step

**20 December 2026 · Owner approval pending · Review pending · No study answers collected.**
This amendment records what the live setup checks on 19 December changed, and how the
ten study answers are collected. The prompt, skeleton, slot order, rubric, scoring, gate
thresholds, Stage 2 rule and every other rule in the plan and in C3 and C4 stay binding
unless a section below replaces them. It authorizes no collection by itself.

## 1. ChatGPT model: `openai/gpt-6.2-astra`, not `gpt-6.3-astra`

The pinned OpenCode 2.3.2 offers Sign in with ChatGPT models only from a fixed list that
ends at `gpt-6.2-astra`/`gpt-6.2-sol` (`packages/core/src/plugin/provider/chatgpt.ts`,
`fallbackModels`, tag `v2.3.2`; the same list is in the pinned binary). `gpt-6.3-astra`
therefore cannot be used with the owner's subscription. Newer OpenCode (v2.6.4, 18
December) allows it, but changing the pinned tool would repeat the setup checks. On 19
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

C3 item 5 and the collector notes (`vm/collector/LEDGER.md`, `SLOT-AUDIT.md`) asked for
independent dispatch and request observers. We use the records the tools themselves keep,
checked by fixed rules (`vm/collector/practice.py`), plus a bait that does not depend on
those records:

- OpenCode's `run --format json` stream and `session export`: steps, tool records,
  retries, errors, the single user message, provider and model.
- For Claude, the native Claude Code transcript in the slot's own `configDir`: assistant
  message IDs, request IDs, tool-use blocks and the resolved model ID.
- The collector firewall's TCP 443 accept and drop counters for each step.
- **Canary.** Root writes a fresh random value to `work/notes.txt` in every slot before
  every message. It is in no prompt. If it appears in any record, a tool read the file:
  that is a boundary breach (verdict FAIL) and collection stops.

Offline, with the pinned OpenCode against a loopback mock, these records showed one
request per plain answer and recorded a refused tool request (`practice.py` tests and the
offline end-to-end check). Live on 19 December both practice questions passed and both
bait questions were declined **without** a tool request (PASS-WEAK). So the live denial
path was **not** exercised; only the offline check covers it.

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
`ATTACH.txt`, the message asks for the code word, and the step passes only if the export
shows the file inline in the single user message and the answer contains the word, with
no tool request. **Collection cannot start until both attach steps pass** (the helper
enforces this).

## 6. Practice slots and rotation

The practice, bait and attach steps reuse one signed-in slot per provider (`claude-02`,
`openai-03`). They are an exploratory setup check, not the slot rotation C3 item 5 asked
to rehearse. We do not run the two-slot rehearsal. Instead, the rotation is enforced by
the helper and is stricter than C3 item 7:

- Every study answer gets a **new, empty slot** (fresh home, OpenCode config, data, cache,
  state, session database and Claude `configDir`), created sealed (root `0700`); every
  other slot must also be sealed before any step runs.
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
helper checks this hash before every study message. The run may take up to 15 minutes.

Each study slot gets one verdict from fixed rules:

| Verdict | Meaning | Collection |
|---|---|---|
| COLLECTED | One request, one answer, no tool request, no retry, request inline, records complete | continues |
| EXCLUDE | A tool request (even refused), a retry or error event, more than one step or native request, a non-zero exit, or no answer | slot counted as attempted; continues; no replacement |
| STOP | Audit evidence missing: run stream, export, export/session match, provider, inline request, Claude transcript; or secret-like text | stops |
| FAIL | The canary appeared | stops; boundary breach |

The first answer is kept as sent, including an incomplete answer or a refusal. Each slot's
private evidence holds the run stream, export, Claude transcript, the answer verbatim
(`answer.md`), a summary with UTC send and finish times, and `SHA256SUMS`. A STOP or FAIL,
or any slot that does not finish cleanly (including a failed sign-in), blocks all later
slots until reviewed.

## Order

1. Install the reviewed helper (disc ISO-14), network off.
2. Run `claude-attach` and `openai-attach`. Both must PASS.
3. The owner approves publishing the frozen plan, C5 and the prompt SHA-256 (a public
   commit) before any study message.
4. Collect the ten slots in order. Then continue with C3 items 8 to 11 unchanged.
