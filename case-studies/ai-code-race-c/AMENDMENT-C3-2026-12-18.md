# Arm C third pre-collection amendment: collect and run in one VM

**18 December 2026 · Astra: OK with fixes (applied) · No answers collected.**
The [isolation preflight](evidence/isolation-preflight-2026-12-18/SUMMARY.md)
showed that host collection cannot meet the plan's Stage 1 boundary without
more work. The Claude Code child reads the owner's normal `~\.claude`
login, writes transcripts into the owner's home, and no OS read boundary or
egress filter was in place. This amendment moves collection into one fresh
disposable Hyper-V VM. The same VM later runs the answers offline if Stage 2
is triggered. The prompt, skeleton, models, slot order, rubric, scoring and
gate thresholds are unchanged. This amendment authorizes no collection by
itself.

**Precedence.** C3 supersedes the original collection boundary, VM creation
and transfer sequence, and execution order. All other frozen rules remain
binding.

## What changes

1. **Collection boundary.** Replace the host's restricted Windows identity
   with a fresh Ubuntu 22.04 LTS VM. It has no host shares, no owner files,
   no copied configuration, and Enhanced Session Mode is off. The only
   owner data that ever enters it are the two subscription sign-ins, made
   inside the VM.
2. **Trusted gate first.** Run the full trusted gate online in the VM
   before any study prompt is sent. The same thresholds apply as on the
   host. If it fails, stop before collection. This also fills the offline
   Maven repository and pulls the pinned PostgreSQL image.
3. **Credentials leave before code runs.** Sign out of both providers and
   remove all accessible credentials before any answer is extracted,
   compiled or run. We do not claim forensic erasure. Answers exist in the VM while it is online only as text that
   nothing executes.
4. **Endpoint changes found in preflight.** The raw-context endpoint
   returned 404 on OpenCode 2.3.2. Save
   `GET /api/session/<id>/context` and the native Claude Code transcript
   instead. Take the resolved Sonnet model ID from that transcript's
   `message.model` field.
5. **Weaker egress claim, disclosed.** We do not restrict egress to named
   provider endpoints. For the collection user only, `nftables` allows
   outbound DNS and TCP 443 and blocks all private ranges, including the
   host. Nothing else in the VM belongs to the owner.

## Accounts inside the VM

- `operator`: an administrator. It installs software, runs the gate, holds
  the evidence store (mode `0700`) and moves evidence between slots.
- `collector`: no `sudo`, no access to `operator`'s home. It runs the
  private OpenCode server and the Claude Code child. The egress rule
  matches its UID.
- `runner`: no `sudo`. It runs the offline gate and the answers. It can
  read only the fixture and, after collection, the collected answer texts.
  Provide a separate, preloaded offline Maven repository. Use rootless
  Docker or equivalent isolation; do not grant generated code access to a
  privileged Docker socket. Verify offline fixture execution before
  collection.

Install the pinned versions: OpenCode 2.3.2 and Claude Code 2.1.330.
Record the installer SHA-256 values.

## Order

1. The owner creates the VM (Gen 2, 4 vCPUs) and installs Ubuntu 22.04.
2. Online: install Temurin 21.0.13+9, Maven, Docker and the fixture. Run
   the full trusted gate. Save its evidence as on the host.
3. Create `runner` with its own Maven repository and rootless Docker.
   Prove that it can run a trusted control offline (Maven `-o`, local
   image) and cannot reach the Docker root socket or `operator`'s home.
   Create `collector`, apply the egress rule and record `nft list ruleset`.
   As `collector`, prove that `operator`'s home, the evidence store and
   `172.21.0.1` are unreachable. Log those checks.
4. The owner signs in as `collector`: Claude Code with the personal Claude
   Pro account, and OpenCode's Sign in with ChatGPT. Use the VM's own
   browser. Type no password or token into chat, scripts or logs.
5. **Preflight both providers** with the harmless host probes: plain
   answer, tool denial, attachment, export, subscription and no paid
   fallback, plus the resolved model ID. Verify that a denied tool request
   is detected on both providers. The OpenAI side was never tested on the
   host, so it must pass here. Disable title generation or verify its
   provider, model, input, subscription billing and separation from answer
   context. Stop if these cannot be established. Rehearse two consecutive
   harmless slots per provider with the full slot rotation.
6. Astra reviews the preflight. The owner approves publishing the frozen
   plan and the prompt SHA-256.
7. **Collect** in the frozen order `claude-01`, `openai-01` … `claude-05`,
   `openai-05`. Give each slot fresh OpenCode config, data, cache, state and
   session database, plus a dedicated Claude Code `configDir`. Carry forward
   authentication only. Stop all previous slot processes and verify prior
   transcripts and state are inaccessible. After each slot, `operator`
   moves that slot's export, context, stdout, stderr, meta and Claude
   transcript into the evidence store, never an authentication file.
   Scripts written in advance automate the rotation, packaging and checks.
8. Sign out of both providers. Remove all accessible credentials,
   authentication stores and browser profiles, then delete the `collector`
   user and its home. Log the checks. Stop on uncertainty. The owner may
   also end the sessions from each account page.
9. Package the collection evidence, record its SHA-256 in the VM, transfer
   it to the host and match the hash. Copy only the collected answer texts,
   preserving slot identities and hashes, into a folder for `runner`.
   Delete the evidence store and all temporary evidence archives after
   verified host transfer. Verify that `runner` cannot access credentials
   or collection evidence. Then set
   the NIC to **Not connected** and shut the VM down.
10. On the host, freeze the static classifications from the text only.
    Apply the Stage 2 rule.
11. **If Stage 2 is skipped,** delete the VM. **If it runs,** boot with the
    NIC still disconnected. Log the interface, route and DNS checks. Rerun
    the trusted gate offline as `runner`, then run the eligible answers
    as `runner` with offline
    Maven, loopback only and Ryuk disabled. Package the results and record
    their hash before reconnecting. If the offline gate fails, stop: report
    the study as inconclusive and do not tune.

## Evidence and privacy

Claude Code injects the account email, an environment snapshot, the date
and the model identity into the model's context. This is provider context.
It is recorded and disclosed, not a breach. It also exposes the denied
`mcp__opencode__skill` tool definition. Record what is exposed. A request to
use any tool still excludes the slot. Never archive authentication files,
cookies, tokens or server passwords, including in private evidence. Review
all public copies for personal identifiers and secrets before publication.
Public copies replace the email,
account and organization IDs, the server password and user paths with
placeholders. Recompute `SHA256SUMS` for the public copies and say so. Keep
the private originals off the repository.

## What this does not claim

The VM separates collection from the owner's files and normal profiles. It
does not hide provider-side context, routing or model updates. Egress is
limited by port and network range, not by endpoint. Answers stay on an
online machine as unexecuted text between collection and the offline run.
Removing credentials is not forensic erasure of the virtual disk.
