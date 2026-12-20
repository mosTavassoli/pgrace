# Arm C C3 collector boundary — draft for Astra

**Credential-free milestone only, after reviewing the bundle.** No login,
provider requests, study collection or evidence extraction. The only guest
entry points are the closed guard and local-only launcher/browser.
[C3](../../AMENDMENT-C3-2026-12-18.md) controls the guest boundary and order;
the frozen plan still governs models, prompts, slots, scoring and exclusions.
Do not use the older untracked VM scripts or rerun either trusted gate here.

## What is already known

- The owner reported the online guest gate and offline `runner` rehearsal
  passed. Attach the original evidence references at review; the offline
  rehearsal does **not** make `runner` offline once the NIC is reconnected.
- The [trusted gate](../trusted-gate/run.sh) creates `/var/lib/armc` mode
  `0755` and its `phase` mode `0644`. A new UID alone cannot protect that
  directory. The [trusted runner](../trusted-runner/README.md) provides the
  two Docker positive controls and sudo listing pattern.
- The [host preflight](../../evidence/isolation-preflight-2026-12-18/SUMMARY.md)
  checked only Claude. It found the normal Claude profile was used, a denied
  tool definition remained visible and title usage was not accounted for.
  Those are findings, not passes for this guest.

## Owner sequence — credential-free, NIC stays disconnected

1. Use the basic Hyper-V console, Enhanced Session off, NIC **Not connected**.
   Follow [offline ingress](PINS.md#offline-ingress) to attach and mount the
   verified ISO. The `stage` wrapper checks the pinned native Firefox ESR
   against installed Jammy dependencies **before** staging or creating
   accounts. It uses a fresh mode-`0700` evidence directory and refuses to
   overwrite logs. If a prerequisite, stage operation, or log write fails,
   stop. Do not install anything or substitute Snap Firefox.
2. Record the evidence path printed by `stage`. Unmount and detach the DVD
   as documented; stop if either fails. With the runner rehearsal quiescent,
   inspect network hooks, brokers and services per [BOUNDARY.md](BOUNDARY.md).
   Supply the complete guest-facing host/LAN/VPN inventory to `run`.
3. In the operator shell, substituting the printed path and appending each
   additional IPv4 address/prefix as a separate argument:
   ```sh
   EVIDENCE=/home/mos/armc/collector-credential-free.REPLACE_ME
   /bin/bash /opt/armc-collector/review/owner-step.sh run "$EVIDENCE" || exit
   ```
   `172.21.0.1` is included automatically. The wrapper creates the new
   locked collector identity and canary, runs `prepare`, then launches
   only the local data-page browser test. Any failed command or log blocks
   the next step; there is no `tee` pipeline or retry. No trusted gate or
   real runner job runs.
4. Stop even on success. Keep the NIC disconnected. Preserve the logs,
   hashes, printed browser-work path and root-owned preparation record.
   `/var/lib/armc-collector-preparation` is a one-attempt lock with state
   `preparing`, `success` or `failure`; an interrupted attempt can remain
   `preparing`. The launcher requires a durable success receipt in
   `guard.log`, the matching evidence directory and current boot, and a
   fresh check of the actual guards. Reboot or firewall reload is a stop,
   not a reason to clear the marker, reapply guards, or reconnect. Any
   phase-replacement rehearsal or runner restoration is separately reviewed.

## Later, separately approved

The browser smoke test is **not** an interactive OAuth sign-in path. An
interactive browser with equivalent confinement and a reviewed online
launcher are still required. [SLOTS.md](SLOTS.md) is a future acceptance
contract, not executable sign-in or inference. Astra must approve the actual
provider/dispatch observers and preflights; the owner must separately approve
publishing the frozen plan and prompt hash before collection.

## Decisions and blockers for review

- The chosen design is an isolated systemd browser, IPv4 only with Quad9
  `9.9.9.9`, no runner user manager or processes, layered runner IP denial,
  and phase-specific listener ports. Confirm the actual inventory and
  offline controls before any later reconnect.
- Confirm each account's entitlement and affirmative no-paid-usage evidence.
  Rehearse fresh native OAuth login per slot, not a copied auth store. The
  subscription transport, approved callback port and required observer
  adapters still need pinned-version review.
- Later: approve the private host evidence destination and one-time transfer
  channel, account-session revocation if needed, and publication separately.

Guest systemd and nft behavior (including Jammy transaction syntax),
native browser compatibility, DNS/OAuth, effective V2 policy, title
suppression, provider routing, observer completeness and auth rotation are
unverified. Do not treat synthetic ledger tests as evidence about a provider.
