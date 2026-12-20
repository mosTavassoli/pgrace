# Arm C seventh amendment: Stage 2 attempt 1 stopped in the gate on a Docker port clash

**20 December 2026 · Owner-approved · Written after attempt 1 and before attempt 2.** No answer was
extracted, compiled or run in attempt 1. This amendment changes no rule about the gate thresholds, the
workloads, the scoring, the static review or the extraction. It fixes how the harness picks PostgreSQL's
loopback host port and allows one disclosed retry of Stage 2.

## What happened

Stage 2 ran once in the offline VM (`stage2.sh run`, disc `armc-stage2-1.iso`, commit `36a7fab`). All
pre-checks passed (NIC down, no default route, runner DNS and direct HTTPS failing, runner denied sudo, the
privileged Docker socket and the operator home, pinned image present, fixture identical to the archive).
The trusted gate then ran:

- `unsafe`: overlap workload 100/100 trials with an overlap (95 across instances), no errors → `gate unsafe PASS`.
- `local`: 97/100 trials with a cross-instance overlap, no errors → `gate local PASS`.
- `room-lock`: its PostgreSQL container did not start. The log shows one failed container start, where
  rootless Docker answered `error while calling RootlessKit PortManager.AddPort(): listen tcp4
  127.0.0.1:32770: bind: address already in use`, wrapped in Testcontainers' retry-limit exception. No
  room-lock trial ran.

The test stopped there, as designed, before extracting any answer. Maven exited 1 and `stage2.sh` stopped.
The evidence was exported unchanged over the approved disk channel: **archive SHA-256
`2fc504c05e504a78d79d7994b21cba6e31cc9011d51ad42212928f875e372ad0`**, received and matched on the host.

Attempt 1 is recorded as **inconclusive**: the gate did not complete.

## Likely cause

The harness let Docker choose the host port. Docker allocated from 32768 upwards (the first two
containers got 32768 and 32769), which is inside Linux's default ephemeral port range. The control apps
open many loopback client connections whose local ports come from the same range, so the likely cause is
that one of them held 32770. The logs confirm the bind failure; they do not show which socket held the
port. Either way it is a harness infrastructure fault, not a control result: the gate's room-lock
criterion was never evaluated. The December offline rehearsal used the same code and did not hit it.

## Change

1. `BookingGateTest.measure` binds PostgreSQL to an explicit loopback host port that is free at that moment
   and below the kernel's ephemeral range (`/proc/sys/net/ipv4/ip_local_port_range`), starting at 20000,
   never 9092, and not reused within a run. It applies to the gate controls and the answers alike.
2. The retry disc's `stage2.sh` performs only this retry: it requires attempt 1's `stage2-started`
   marker and attempt 1's output with the archive hash above, creates a new root-owned marker
   `stage2-retry-started`, and removes leftover non-running study containers from attempt 1 (trusted gate
   controls only), then requires none. Every other check is unchanged. The retry runs the **full** gate
   again, first; if the gate fails, Stage 2 stops and is reported inconclusive with no further attempt.

## An explicit exception to the frozen stop rule

The frozen plan (C3 item 11) says that if the offline gate fails, we stop, report the study inconclusive
and do not tune; it also says not to rerun silently. This retry is an **explicit, owner-approved exception**
to that stop rule, not compliance with it. We accept it because the gate did not fail its thresholds: one
control could not start for an infrastructure reason, no answer was extracted, and no answer outcome is
known to anyone. The fix changes only port selection, not thresholds, trials, timing or scoring. Attempt 1
stays in the record as inconclusive, and the exception is disclosed here, before the retry, and in the
results.

## Outcome of the retry (added after it ran)

The retry ran once in the VM from disc `armc-stage2-4.iso` (commit `0e97172`, SHA256SUMS
`f4509157a41026ddfa98442a9d6b274a9fe9057e98ba59714ea460ccf6db3131`), after Astra and Sol gave GO. All
pre-checks passed, and the marker `stage2-retry-started` was created. Within seconds, before the first
control's container, the new port picker threw `java.io.IOException: No free loopback port below the
ephemeral range`. No gate line was written; no answer was extracted, compiled or run. The evidence was
exported and matched on the host: **archive SHA-256
`3d744895d59ec60b9900b8caa011831a5067af88e3a26be1ffff17fa535d75fe`**.

The retry is recorded as **inconclusive**. The first explanation offered (an ephemeral range starting below
20000) was wrong: the VM reports `32768 60999` and had five listening sockets. The cause was found
afterwards and is a defect in this amendment's fix; see Amendment C8.
