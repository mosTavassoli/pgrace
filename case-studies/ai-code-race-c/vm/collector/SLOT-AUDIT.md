# Blank Arm C slot record — private, no secrets

One copy per slot, including stopped attempts. Use `not observed` or
`not applicable` with a reason; never infer a pass from blank fields.

| Before send | Value/evidence reference |
|---|---|
| Slot ID, practice/study classification, creation UTC, one-send marker | |
| Guest identity, collector UID, cgroup/mount boundary, nft snapshot and probe IDs | |
| Fresh work/HOME/XDG/configDir/session DB; old process and prior-canary check | |
| Auth-only rotation method and evidence; no other slot state or credentials | |
| OpenCode/Claude binary versions, hashes, requested model ID, no suffix | |
| Input hash, provenance, effective config hash, effective agent/instruction and tool policy review | |
| Sanitized subscription/auth/entitlement, no keys/fallback/overage/prepaid use; owner signoff | |
| Loopback server identity, healthy/unauthorized probe results; credential excluded | |
| Title/other background request policy, observable accounting method and result | |

| After send | Value/evidence reference |
|---|---|
| Send/finish UTC, exit statuses, exact redacted commands, session ID | |
| Stdout JSON/stderr, export, context HTTP status/body, native Claude JSONL (or N/A reason) | |
| Attachment bytes/hash compared, prompt count, observed session/child IDs, any continuation | |
| Requested and resolved model IDs and source fields, variant/effort, observed routing and billing evidence | |
| Visible system/context inventory (incl. date, environment, provider instructions/account fields); unknown upstream portion | |
| Defined tools, requested tools and IDs, denial metadata, execution/results, independent no-execution evidence | |
| Inference ledger: main, title, other calls, retries, provider/model, input summary, context separation and subscription evidence | |
| First answer text and SHA-256 (or missing reason), sealed artifact list and hashes | |
| Stopped children/listeners, previous state quarantined, evidence inaccessible to collector | |
| Disposition: practice pass/fail, attempted eligible/excluded/missing, or not collected; reason, stop point, review signoff | |

Never save keys, cookies, bearer tokens, server passwords or raw login
state in this record or archive. If a candidate evidence file contains
secrets, stop; don't seal it as evidence. Record the omission and keep only
an approved secret-free diagnostic or redacted derivative with its own hash.
The native Claude transcript may include personal identifiers and private
environment context. Keep approved secret-free private originals off-repo.

Attach the sealed plan and all three [independent ledger](LEDGER.md) hashes,
verified observer identities and calibration references, coverage interval,
verifier exit status and any exclusion. A filled form or empty result list
is not an observer pass; zero title requests must be independently observed.
