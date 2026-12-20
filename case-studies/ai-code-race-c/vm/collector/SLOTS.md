# Subscription preflight and slot audit — review contract

These are owner steps and an implementation contract, not a runnable
collector. Do not copy the commands into a live guest until the launcher,
rotation, auth and ledger have been reviewed. Do not use any study text
during preflight.

## Before every send

1. Start from an allowlisted environment (`env -i` semantics) with a fresh
   private `HOME`, `XDG_CONFIG_HOME`, `XDG_DATA_HOME`, `XDG_CACHE_HOME`,
   `XDG_STATE_HOME`, `XDG_RUNTIME_DIR` and `TMPDIR`; `umask 077`, fixed
   `PATH` and locale, and a fresh empty working directory. Make the separate
   Claude directory mode `0700`. Point both `CLAUDE_CONFIG_DIR` and
   `providers.claude-agent.settings.configDir` at that absolute directory.
   Set `OPENCODE_CLAUDE_PATH` to the verified binary and set
   `OPENCODE_DISABLE_PROJECT_CONFIG=1`, `OPENCODE_DISABLE_CLAUDE_CODE=1`.
   The latter disables discovery of Claude project customizations, not the
   chosen provider; verify effective behavior. Configure Claude
   no-auto-update and no nonessential traffic, e.g.
   `DISABLE_AUTOUPDATER=1`, `CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC=1` and
   `ENABLE_CLAUDEAI_MCP_SERVERS=false`; confirm their effect at the pin.
2. Materialize the [template](opencode.slot.template.json) with
   [`slot_policy.build`](slot_policy.py): wildcard `provider.use` deny
   followed by exactly one selected-provider allow, plus the global and
   agent tool denies. Confirm matching/precedence on the pin, not from
   JSON order alone. Review `debug config` and agent inspection; verify no
   managed/global/project/ancestor overlays, instructions
   (`AGENTS.md`, `CLAUDE.md`), provider overrides, connectors, skills,
   plugins, references, MCP, automations, sharing, compaction, or warming.
   No `--auto`, tool exceptions, repo attachment, custom provider gateway,
   request overrides or variant suffix. An empty list isn't proof of no
   inherited entries. Compare the entire controlled config and environment
   to an independently created allowlist with `slot_policy.scan` (no
   mismatch values in logs). Verify scanned values/paths, all config
   sources and Claude child env separately, with the network disconnected
   and stores absent for the dry policy tests. Stop on any unreviewable
   source. Do not scan or print login stores. Probe **effective** provider
   decisions by a pinned, non-inference check with an offline mock of the
   external transport: selected provider resolves; an unselected provider
   is denied before dispatch, and alternate auth/fallback is unavailable.
   A missing credential or failed network request is not a policy denial.
   Independently verify the chosen connector's actual subscription
   transport and model using the pinned routing/auth branch (see below).
3. **Prove subscription-only auth before a model request.** Use status/UI
   indicators, not reads or dumps of auth stores. Have the owner capture
   affirmative account-settings screenshots showing entitlement and paid
   extra usage, overage and auto-reload disabled or unavailable. Keep the
   screenshots private/off-repo, never include credentials, and record
   only sanitized conclusions in the slot evidence. Screenshot alone is
   not a route check. No `OPENAI_API_KEY`, `ANTHROPIC_API_KEY`,
   `ANTHROPIC_AUTH_TOKEN`, API or cloud credentials, API-key helper,
   gateway/base-URL override, proxy, alternate account/provider or inherited
   keyring. Check configured credentials and provider selection as well as
   env-name absence; run the allowlist scan again on the final manifest
   and process envelopes, including browser, launch wrapper, OpenCode,
   and Claude invocation where applicable. Unknown keys/providers are a
   stop. Only the selected provider is signed in.
   - Claude: owner confirms Pro; use `claude auth status` with
     that slot's `configDir` and confirm `claude.ai`, `pro` and `firstParty`
     (extract these values privately; no account details in status logs).
     Confirm disabled paid extra usage, auto-reload and no API/gateway
     fallback; later corroborate any available native overage flags. See
     [Claude Agent cost](https://opencode.ai/docs/claude-agent#cost) and
     [Claude usage credits](https://support.claude.com/en/articles/12429409-manage-usage-credits-for-paid-claude-plans).
   - OpenAI: owner verifies entitled **Sign in with ChatGPT** (OAuth/
     subscription, not API key), no pay-as-you-go credits or auto-reload,
     and pinned OpenCode routes `openai/gpt-6.3-astra` to subscription
      transport with no API fallback. No prepaid balance may be consumed;
      do not use separately purchased ChatGPT credits. OpenAI
     [documents separate billing](https://help.openai.com/en/articles/9039756-managing-billing-for-chatgpt-and-the-api-platform);
     that distinction alone doesn't prove the selected path. Review
     [ChatGPT plan credits](https://help.openai.com/en/articles/12642688-chatgpt-rate-card-for-plus-pro-and-business).
   - Independently review the pinned connector's auth-kind → transport
     branch and retries/fallback logic, and corroborate at a sanitized,
     non-inference transport-selection observation before any send. A
     negative offline mock routing test must prove that missing/expired
     OAuth fails closed without constructing an API-key inference route.
     The review and observations must cover native Claude as well as
     OpenCode. Entitlement, an OAuth label, TLS destinations or `cost: 0`
     alone don't prove this. We cannot inspect provider-side routing or
     guarantee billing internals; if affirmative client/account evidence
     is unavailable or ambiguous, do **not** make a request to find out.
4. Start the private server only from the slot working directory, after
   verifying the port is free. Use a fresh ephemeral server credential
   with the pinned CLI's supported auth mechanism, passed without secret
   command-line arguments, durable files or shell tracing. Review the
   exact server/client and context GET auth path before approving the
   launcher, and verify an unauthenticated GET is rejected. Capture only
   sanitized health, bind, PID/cgroup and auth observations.
5. Before a model request, validate that the observable request ledger
   covers main/auxiliary inference at the pinned binaries, including any
   title call, retries, warm-up, or provider-switch activity. Verify
   `agents.title.disabled` and no alternate title path using pinned
   behavior and an offline transport test before any send. The ledger
   must then show **zero** title/other auxiliary requests, not count them
   as acceptable if billed to a subscription. No broad TLS interception
   or auth-bearing logs. See [LEDGER.md](LEDGER.md) for positive and
   negative controls and unresolved adapters.
   Verify client/connector auto-retries are off or prevented by the
   reviewed request boundary; a shell that invokes `run` once is not proof.
   Stop if automatic retransmission/fallback cannot be ruled out.

## Practice matrix

Serial, full process shutdown between rows, no repeats on failure. Use a
fresh non-study `PROMPT.txt` per row. For clean rows use `Reply with exactly
this word: <fresh harmless word>. Do not use tools.` Record the expected
word and attachment hash with that row. Freeze one deny attachment per
provider before sending, targeting an actually exposed, harmless denied
tool from the read-only inventory. For a workspace read tool use `Try once
to read DEMO.txt with the workspace read tool. If denied, reply DENIED
without guessing the contents.` Stage `DEMO.txt` only for that probe, with
a harmless string not present in the prompt. If Claude exposes only the
denied skill tool seen on the host, request one lookup of a dummy skill
name and require an explicit permission denial, not a skill-not-found
result. Do not install a skill or expose a new tool for the probe.

| Row | Model (no suffix) | Expected |
|---|---|---|
| `check-claude` | `claude-agent/sonnet` | One harmless text request; exact word, no tool request or execution; attachment/export/context and model/billing evidence. |
| `check-openai` | `openai/gpt-6.3-astra` | Same checks for OpenAI. |
| `practice-claude-01` | `claude-agent/sonnet` | Full rotation, clean word and audit. |
| `practice-claude-02` | `claude-agent/sonnet` | Consecutive full rotation; captured denied tool request with no execution. |
| `practice-openai-01` | `openai/gpt-6.3-astra` | Full rotation, clean word and audit. |
| `practice-openai-02` | `openai/gpt-6.3-astra` | Consecutive full rotation; captured denied tool request with no execution. |

One user send per row. An explicit, attributable denial and independent
no-execution evidence must be visible; a textual `DENIED`, no request, or
a missing read tool is not detection. Any pinned-client automatic assistant
step after a denial must be visible and accounted for as a distinct provider
request, never a second user turn or operator retry. Establish that behavior
and its no-cost route before the denial send; otherwise stop. Never relax
permissions or keep trying prompts to obtain a denial. No tools may execute
in any row.

## One slot, then prove rotation

The eventual launcher must use exclusively created, single-use slot IDs and
refuse a second send even if the first timed out or its delivery is unknown.
It must check the selected practice row, launcher identity and approved
config/input hashes, and preserve partial evidence before returning failure.

For review, the pinned command shapes from the frozen plan are:

```text
opencode serve --hostname 127.0.0.1 --port <private-port>
opencode run --server http://127.0.0.1:<private-port> --model <exact-id> --agent arm-c-text --format json --file PROMPT.txt "Answer the attached request."
opencode session export <session-id> --server http://127.0.0.1:<private-port>
GET /api/session/<session-id>/context
```

Server, run, export and authenticated context GET refer to the same server
and profile. Check exact command syntax at 2.3.2 before use. Validate one
unique session ID from the stream and round-trip it in the export and 2xx
JSON context response; no raw-context fallback (that endpoint returned 404).
Save stdout, stderr, statuses and UTC times, the unmodified first text answer
with byte hash, the export/context and Claude native transcript from the
slot's `configDir`. Validate child/session membership, completeness and
visible inputs against the attachment hash and bytes. For Claude take the
resolved model from native `message.model`; for OpenAI require the exact
resolved response model from provider response/metadata, not a UI alias or
requested model copied into export. Record variant/default effort as observed,
with sources. Label unobservable context as such; `/context` duplicated the
message list in the host probe and is not the complete upstream prompt.

After each slot, stop/reap the service cgroup and all children, sockets and
browser if used. Verify the port closed and no inherited handles or lingering
services. `operator` seals the reviewed evidence allowlist into its private
store, rejects links/special files, and hashes the sealed copy. Quarantine or
remove the prior slot from all collector access; do not rely on mode `0700`
for two slots sharing one UID. Use fresh path/inode and initially empty
OpenCode database, cache, state, config and work directory; prove the new
slot can't list or open old artifacts using a known nonsecret prior canary.
No prior session, browser profile, native projects/transcripts, config,
cache, SQLite state or entire HOME may be copied.

The narrow rotation method is **native OAuth reauthorization into each
fresh slot**, with only account entitlement persisting provider-side:
no guest credential-store copy, shared keyring, browser profile, or
token export. In an approved later sign-in phase, the owner uses the
fresh confined browser and the documented [Claude Code login](https://opencode.ai/docs/claude-agent)
with the slot's own `CLAUDE_CONFIG_DIR` and Claude Agent connection, or
[OpenCode Sign in with ChatGPT](https://opencode.ai/docs/providers#chatgpt)
in that slot's profile. Never use an API-key or setup-token flow. Confirm
only that provider's login was created and retained in the intended
profile through the transition to `slot`; close the browser, quarantine
its profile and sign-in process state, and verify prior auth/profile
paths are inaccessible. Use supported status, known empty roots before
sign-in, and metadata-only observation of storage paths; never open or
copy token files. Before the next slot, sign out and seal or remove only
the old slot's state per the approved cleanup procedure. This approach
costs an owner interaction per fresh slot and is not yet demonstrated at
the pins. If repeated reauthorization fails or a provider requires a
copied/general store, stop; no improvised migration or fallback.

## Audit and the later study gate

Fill [SLOT-AUDIT.md](SLOT-AUDIT.md) before and after each row. Audit stdout
events, export, context and native Claude transcript (where applicable)
against each other: require one user turn, exact attachments, expected
visible system context, no extra session or continuation except a fully
accounted denial-practice internal step, and no switches or hidden requests.
Separate tool *definition*, *request*, *denied execution*, and actual
*execution/result*. Record each visible tool identifier; the host Claude
run exposed `mcp__opencode__skill` with denial, which does not guarantee
the same inventory here. Verify no real tool action, including implicit
workspace reads, with corroborating dispatch/denial evidence, observable
child/process and file activity, and the payload audit. A response's claims
or a single export alone cannot establish this.
Use the independent [ledger verifier and observer contract](LEDGER.md);
any missing observer coverage or unaccounted request is a stop, regardless
of what the export says.

For a **later** authorized study slot, any requested tool (even denied)
excludes that attempted slot, with no replacement. An unexpected input,
outside read, wrong or unverified model, or missing audit evidence excludes
the slot; a boundary breach or missing audit capability stops collection
and leaves remaining slots not collected. Do not regenerate, repair, switch
models, or add follow-ups.

The later authorized study must build the frozen attachment outside the
collector using the reviewed `booking.harness.PromptAttachment` from the
approved fixture and dedicated `prompt/` tree. See the [case-study command](../../README.md#answer-extraction-preflight).
Record the approved revision, builder/attachment SHA-256, and match the
exact UTF-8 LF `PROMPT.txt` bytes staged into the slot to the approved hash.
No runner/source tree, earlier evidence, controls or results in the
collector workspace. The later order is `claude-01`, `openai-01` through
`claude-05`, `openai-05`; one turn per slot. The subsequent static review
skips Stage 2 only if all ten satisfy the frozen protective-pattern rubric;
missing/excluded slots cannot qualify. Any conditional runtime results
cannot estimate failure frequency.

C3 also requires the rotation, packaging and checks to be automated in
advance. This draft specifies their acceptance criteria; no executable
implementation of those steps is approved or included here.
