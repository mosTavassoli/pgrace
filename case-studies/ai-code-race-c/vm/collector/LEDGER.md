# Independent dispatch and inference ledger

[`ledger.py`](ledger.py) is an offline verifier, not a provider connector or
an observer. It consumes three allowlisted, separately sourced JSON logs.
The owner supplies a root-controlled plan JSON with `slot`, unpredictable
`window`, `provider`, `mode`, `sources` (role to observer ID),
`opened_ns`, `closed_ns`, and optional `continuation`. Times are integers
from the same guest `CLOCK_MONOTONIC` clock. Set `opened_ns` before any
slot process starts and `closed_ns` after the whole cgroup and all helpers
are gone. Seal plan and raw sanitized observer files separately, with
hashes. Do not accept collector-written files or derive three logs from the
same export. Observer IDs in JSON are not authentication: verify actual
producer binary/config hashes, provenance, read/write access and coverage
out of band. Then use:

```text
python3 -B ledger.py plan.json permission.json execution.json inference.json
```

Each trace has `role`, `source`, `records`. Records have `seq` (starts at 0),
`mono_ns`, `kind`, `slot`, `window`; begin/end add `healthy: true` and
`lost: 0`. Missing end marker, sequence gap, loss, clock disagreement,
unknown fields or events, or a request outside the overlapping lifecycle
window hard-fails. Each middle record also has `id` and:

| Observer role | Must independently observe | Event kinds and fields |
|---|---|---|
| `permission` | Every attempted tool dispatch and the policy decision at the dispatch boundary | `attempt`: `tool`; `denied`: `tool`, `decision: "policy-deny"`; pair by exact dispatch ID |
| `execution` | Every tool entry/side effect boundary, including in-process reads, native Claude handlers and child tool processes | `executed`: `tool`; any event fails |
| `inference` | Every real transport write for model inference by OpenCode **and** its native child, including title, summary, warming, retry, fallback and adapter continuations | `request`: `provider`, `model` (dispatched model key, not resolved response ID), `route`, `purpose`, `retry` boolean, `turn` integer |

Use the sanitized route labels `chatgpt-oauth` and `claude-code-pro-oauth`
only for positively observed pinned transport branches. DNS, TLS peer,
stdout, `opencode export`, and Claude "cost" aren't that observation.
Use exact sanitized `main`, or a single `denial-continuation` predeclared
only for a deliberate denial rehearsal. Compare the separate response
evidence for the **resolved** model ID. The verifier rejects any unaccounted
inference including title calls, no primary call, a duplicate, a retry, an
unexpected continuation, or a wrong route. A valid denied study tool
request yields **EXCLUDE**, never PASS, and receives no replacement.

## Required calibration before any provider inference

Run local mock controls with network disconnected: a known denied dispatch
whose ID appears at the permission boundary but not at the execution
boundary; a synthetic local tool action that the execution observer
positively detects; a known primary inference transport record plus an
injected title, retry, automatic continuation and wrong route, each of
which must be detected and rejected. Establish how the observers detect
loss and start/end coverage. Audit the pinned build for bypasses around these
observers, including Claude native SDK/child calls and OpenCode in-process
tools. Never record prompts, auth headers, browser cookies, credentials,
full URLs with parameters or response bodies in these streams. Capture
only the enumerated sanitized fields through operator-controlled log
descriptors or a reviewed equivalent. Preserve and stop on loss or spill.

Host tests use synthetic observer logs only. **Actual pinned-version
observer adapters are not included or validated.** A generic syscall trace,
encrypted network flow count or model log alone cannot prove coverage or
attribute same-process dispatches/HTTPS. If there is no independently
reviewable instrumentation point for both pinned providers, every
inference remains NO-GO. This does not block the closed, credential-free
guest launcher/browser milestone.
