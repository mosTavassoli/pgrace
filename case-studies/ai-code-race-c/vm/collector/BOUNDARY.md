# Guest boundary and egress acceptance checks

Credential-free implementation and separate later online acceptance checks.
The operator owns the launcher, rules, probe tools and evidence.
Run probes with a clean environment and deadlines. Save UTC times, identity,
arguments, stdout/stderr and status; don't save full environments, auth
output, secret-bearing process arguments or private file contents.

## Local isolation

- New non-admin `collector`, fresh primary group, no supplementary groups,
  sudo/polkit grants, Docker contexts/groups, user lingering, or unconfined
  PAM/SSH/GUI login. Use a locked password and administrator-mediated launch.
  Do not reuse `mos` or `runner`. Stage only the active input, the approved
  runtime files and fresh private slot state. Operator evidence mode `0700`,
  outside every collector-visible path.
- [`guest-launch.py`](guest-launch.py) runs a fixed transient systemd unit,
  as `collector` with an empty capability set, `NoNewPrivileges=yes`,
  `ProtectSystem=strict`, `ProtectHome=yes`, a private tmp and private
  network namespace, and `KillMode=control-group`. It masks `/var/lib/armc`
  and overlays `/run`, including Docker, user buses, and resolver sockets;
  the script probes both rootful socket spellings. Only its new work path
  is writable. Verify home paths resolve under `/home` on this guest and
  inspect mount aliases or alternate socket paths before running. The
  native headless Firefox child has the same confinement, a new profile and
  only a fixed data URL. Do not accept a fallback to Snap, `--no-sandbox`,
  a remote debugger, the operator desktop/browser, or bare `sudo -u`.
  This does not implement a headed, networked OAuth browser.
- Inventory all reachable local brokers (system resolver bus, proxy,
  container services, local network relays, user buses/keyrings); prevent
  access, not just inherited variables. No inherited socket handles, no
  mappings or privilege paths for a collector rootless runtime, and no
  caller-supplied executable, environment, or URL. The browser may need an
  unprivileged user namespace for its sandbox; that is not permission to
  start rootless Docker. Check absent subordinate mappings, no Docker
  context/socket or alternate listener, and the IPv4, IPv6 and Unix-socket
  controls. If browser sandboxing and the
  chosen restrictions conflict, stop rather than disabling the browser's
  sandbox or launching out of confinement.

| Positive control first | Required denial or cross-check |
|---|---|
| Operator's `LC_ALL=C` command-specific `sudo -n -l -U mos -- /usr/bin/true` policy lookup succeeds. | Query `sudo -n -l -U collector` and the same command-specific listing for `collector` as administrator. Whole listing must be a single explicit user denial (exit 0 **or** 1); command-specific check must deny (exit 1). Prompt, parser error or unknown user is not proof; do not execute the command. |
| Before stopping Docker, query `/info` and the pinned image on both explicit Unix sockets. Verify socket inode type and owners (root vs runner), the runner-owned `0700` runtime and bus, runner-owned active service PID, distinct daemon IDs, rootless only on runner, exact runner data root, and matching local image IDs. Persist original service, active/enabled/mask, linger and slice-filter state first. No pulls or containers. | Rootful socket remains live in the host namespace; verify both aliases and the new read-only `/run` mount, then probe from the collector. The runner socket and bus instead count as **intentional service absence** only after the positive original controls, current guard checks and host runtime absence. A missing optional broker is recorded as not exercised. Inventory TCP/container aliases and other rootless sockets separately. |
| Owner reads a known nonsecret marker in `~mos/armc`, a `runner`-readable fixture marker, `/var/lib/armc/phase`, and a fresh evidence canary from intended identities. Collector proves it can write and read its own canary **first**. | Compare mount information against the host, then check listing/traversal and direct opens. `EACCES`/`EPERM`, `ENOENT` after a verified mask on a confirmed present path, and verified intentional service absence are separate results. Other missing paths or errors are not passes; listing `/var/lib/armc` is a breach even if the archive is unreadable. |

## Network control and phase transactions

[`render_egress.py`](render_egress.py) prints a standalone `inet`
`armc_collector_review` nft transaction; it never installs rules. Inputs
are the verified collector and runner UIDs, **all** existing runner subuid
ranges, actual host IPv4 addresses/prefixes and the phase. The only approved
public DNS resolver is [Quad9 Secure recursive DNS](https://quad9.net/service/service-addresses-and-features/)
`9.9.9.9` (IPv4 only). Supply every reachable host
IPv4 address (even an address outside private ranges), every guest-facing
LAN/VPN prefix and any NAT/rewrite involved; `172.21.0.1` is always blocked.
Use literal addresses, not inferred endpoint IPs.

Renderer flags: `--collector-uid`, `--runner-uid`,
`--runner-subuid START-END` (repeat), `--host-network IPv4[/LEN]` (repeat),
and `--phase closed|signin|slot`. `closed` drops all collector IP and has
no listener; `signin` takes only `--callback PORT`; `slot` takes only
`--server-port PORT`. If a pinned sign-in requires another listener, stop
for review rather than silently permitting it.

While disconnected, inspect all existing nft/iptables/Docker hooks,
interfaces and routes. Require a successful `nft -j list tables`
inventory, parse it and prove the `inet` table is absent; a failed lookup
or malformed inventory must stop, not imply absence. Review the
output, use `nft -c -f` on the draft file, then apply once with `nft -f`
only after approval. For replacement, stop the prior phase's entire
cgroup/browser/helpers, verify no remaining listener or established
collector connection, and save the old ruleset and counters. Render the
next phase with `--replace`; run `nft -c -f <new-file>` then exactly one
`nft -f <new-file>`: it flushes, deletes and recreates **only its own
table** in one atomic transaction. This avoids retained set elements and
does not open a between-command gap. Verify the loaded policies, including
the runner drop and precise loopback port, before starting the next
phase; typically return via `closed`. Test Jammy support and actual
replacement offline with no collector process, then return to `closed`
and rerun guard `verify`. A syntax error, changed inventory, or missing
table is a stop. Never run global flush or split the transaction.
Snapshot `nft list ruleset` and counters before and after the
probes; verify actual hook order, any DNAT/redirect, and no bypassing forward
or bridge path. If the inventory or packet attribution cannot be established,
do not reconnect. Keep the console available; on failure disconnect the NIC
and preserve the rules, counters and logs. A reboot or firewall reload
invalidates the checks; keep the NIC disconnected pending review.

Later online collector policy: IPv4 only, tightly scoped localhost TCP for
the active phase, UDP/TCP 53 only to `9.9.9.9`, TCP 443 to public IPv4,
and otherwise drop. No UDP 443 or IPv6
egress, including IPv6 DNS; stop if the approved login can't work on IPv4.
Check loopback ports before each start, including listener identity and bind
address. Allow the callback port only during sign-in, not slots; never reuse
an occupied port. Use a direct resolver in the collector namespace (private
`resolv.conf`, verified NSS config using `files dns` for hosts), not
`127.0.0.53` or a host/gateway resolver. Hide or deny resolver and proxy
broker sockets. Don't change guest-wide resolver config.

### Runner shutdown and independent offline guard

We choose quiescence rather than leaving rootless networking registered on
the live guest. With NIC disconnected, [`guest_guard.py`](guest_guard.py)
first repeats both daemons' identity checks and inventories runner subuids,
loads the closed nft policy, stops the existing rootless Docker user
service, disables runner linger, runtime-masks `user@UID.service`, and
stops its runtime directory unit. It requires no runner sessions or
processes under any of those UIDs (including saved/fs UIDs), and no
`/run/user/UID` (no rootless Docker, D-Bus or its local proxy). It does
not edit rootless storage, images, user configuration, or old gate files.

The independent BPF guard is `IPAddressDeny=any` on the runner user slice.
The verifier compares successful IPv4 and IPv6 root loopback connects with
root probes denied inside that slice: nft's runner UID drop cannot explain
those denials. Missing loopback positive controls are a stop, not proof.
nft additionally drops the runner UID and all mapped subuids
even outside that slice. Neither layer is a Unix-broker policy on its own;
quiescence removes runner clients and helpers. Before and after this
transition, inspect running units/timers, `loginctl`, `ss -lntup`/`ss -lx`,
`ip netns list`, route/bridge and nft/iptables state. Confirm no runner
broker or root-owned helper remains (RootlessKit, slirp4netns/pasta, TAP,
forwarding/redirect, detached container/shim, resolver/proxy or accessible
runner login/job path). Preserve a sanitized inventory without process
arguments, environment, or auth data. An unexplained helper, scheduled
runner job, shell or remotely reachable login path is a stop. Do not
permit `su`, `sudo -u runner`, standalone runner jobs or restart through
another cgroup once quiesced. This verifies the actual guest with the
operator as the trusted admin; it does not prevent root from undoing it.

Keep the guard verified, runner quiescent and its runtime mask in force
until that later, separately approved phase ends. A kernel boot ID change
invalidates the root-owned one-attempt record for further launches, even
if some state persists. A reboot or firewall reload is a stop; do not
reconnect or delete the marker. Browser launch requires `success`, a
matching durable guard log receipt, and fresh live guard verification.

### Later runner restoration — reviewed separately, no automatic restore

1. Keep the NIC **Not connected**. Require credential removal and verified
   handoff, terminate collector processes, and save the current rules and the
   original runner snapshot from the preparation record. Review any reboot,
   missing snapshot, unexpected unit state or existing policy before changes.
2. With no collector left active, remove the runner nft drop by deleting
   **only** the owned `inet armc_collector_review` table (validate a
   `delete table inet armc_collector_review` transaction with `nft -c -f`
   before one `nft -f`), and verify the resulting inventory. Restore
   `IPAddressDeny`/`IPAddressAllow` to the recorded slice baseline (empty
   for accepted preparations), removing only the runtime override this
   milestone created. Review `systemctl set-property --runtime
   user-UID.slice IPAddressDeny= IPAddressAllow=` for the recorded empty
   baseline, then verify the values and effective filter state; remove
   only milestone-created runtime drop-ins if needed. Use a reviewed
   systemd runtime reset/reload and
   verify actual properties and cgroup filters; never use a broad
   `systemctl revert` or flush unrelated rules.
3. Remove only the runtime `user@UID.service` mask introduced here
   (original must be unmasked), restore the recorded linger setting and
   manager/runtime active state, then bring the existing runner Docker
   user service back to its recorded active/enabled state. Do not
   reinstall it or change config. Compare the resulting state with
   the original record; if any unrelated mask/property exists, stop.
4. Repeat the trusted socket/service/ownership/rootless checks and match
   daemon and pinned local image IDs to the pre-stop record and original
   rehearsal. Verify the trusted fixture and runner-owned
   `~runner/.m2/repository` are intact and usable with Maven `-o`
   (no settings/credentials imported, no download or pull). Reprove the
   NIC, route and DNS isolation and run the separately approved fresh
   trusted offline gate before any Stage 2 answer. Any mismatch is a
   stop, not a reason to repair, fetch replacements or repeat the gate.

### Later online credential-free probes — not this milestone

Use owner-approved test destinations and harmless DNS queries/TLS handshakes
or unauthenticated non-model connections. Do not send requests to inference
endpoints. Before enabling network use by `collector`, qualify the tools and
destinations from an authorized operator path, including a known listening
test endpoint for denied-port comparisons. Prove each allowed collector
path, then run denials from the same real launcher. Use fresh DNS queries
and direct-IP HTTPS with normal certificate/SNI validation, no proxy,
redirect, retry, or saved curl config. Record resolved and connected IPs and
the corresponding nft counter deltas. A dead host, broken probe, cached lookup
or certificate error isn't proof of a firewall denial.

| Probe | Expected |
|---|---|
| Collector direct DNS to each approved resolver (UDP and TCP), then normal NSS lookup; TLS to approved public HTTPS target | Allowed; verify destinations and counters. |
| Collector to `172.21.0.1`, discovered host/private destinations (including private DNS), guest non-loopback local IP, and one non-approved resolver on 53 | Drop in the matching rule; no successful connection/response. Verify the target route and baseline where safely possible; otherwise require an unambiguous counter hit, not a timeout alone. |
| Collector public TCP 80, UDP 443 and alternate UDP/TCP ports; IPv6 public, private and loopback attempts; other IPv4 loopback ports | Drop. If IPv6 has no route, record that separately and verify the loaded IPv6 rule; a no-route error didn't exercise nft. |
| Private OpenCode listener later, while no model request is allowed | Bound only to `127.0.0.1`; client with ephemeral auth reaches it, without auth does not. No unapproved loopback peer/broker on any allowed port. |
| Runner direct DNS (UDP/TCP), normal resolver/broker path, direct known public IPv4 HTTPS and IPv6, host IP and loopback | None reachable. Contrast with same approved positive operator/collector targets; record blocked packets/guard hit or independently established no-route/broker isolation. Verify runner rootless network backend attribution, not just the runner shell. |

### Official endpoint references, not an allowlist

- [Claude Code network requirements](https://code.claude.com/docs/en/network-config#urls-to-allow)
  list `claude.com`/`claude.ai` for sign-in, `platform.claude.com` for
  OAuth exchange/refresh/revoke, and `api.anthropic.com` for model traffic
  and other flows. The browser may need identity/challenge hosts. Disable
  nonessential traffic and Claude.ai MCP connectors where supported and
  verify the child inherits the controls.
- [OpenCode ChatGPT provider](https://opencode.ai/docs/providers#chatgpt)
  documents the subscription connection; [OpenAI's network guidance](https://help.openai.com/en/articles/9247338-network-recommendations-for-chatgpt-errors-on-web-and-apps)
  lists `*.auth.openai.com`, `*.chatgpt.com`, related browser domains and
  Codex WebSocket traffic over TCP 443. This isn't an exact 2.3.2 routing map.
- Download/update destinations are listed in [PINS.md](PINS.md), not required
  model endpoints. CDN, discovery, OAuth, telemetry and resolved IPs can
  change. TCP 443 still permits arbitrary public destinations, and DNS/HTTPS
  can carry data. This filter cannot attest to OAuth, billing, provider
  internals, or the absence of all outbound side channels. Do not use TLS
  interception or save secret-bearing traces.
