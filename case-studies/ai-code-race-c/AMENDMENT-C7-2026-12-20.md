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
- `room-lock`: its PostgreSQL container never started. Rootless Docker answered
  `error while calling RootlessKit PortManager.AddPort(): listen tcp4 127.0.0.1:32770: bind: address
  already in use`, and Testcontainers' retries hit the same error. No room-lock trial ran.

The test stopped there, as designed, before extracting any answer. Maven exited 1 and `stage2.sh` stopped.
The evidence was exported unchanged over the approved disk channel: **archive SHA-256
`2fc504c05e504a78d79d7994b21cba6e31cc9011d51ad42212928f875e372ad0`**, received and matched on the host.

## Cause

The harness let Docker choose the host port. Docker allocates from 32768 upwards (the first two
containers got 32768 and 32769), which is inside Linux's ephemeral port range. The control apps open many
loopback client connections whose local ports come from the same range, so the next port Docker picked
was already held. This is a harness infrastructure fault, not a control result: the gate's room-lock
criterion was never evaluated. The December offline rehearsal used the same code and did not hit it.

## Change

1. `BookingGateTest.measure` binds PostgreSQL to an explicit loopback host port that is free at that moment
   and below the kernel's ephemeral range (`/proc/sys/net/ipv4/ip_local_port_range`), starting at 20000,
   never 9092, and not reused within a run. It applies to the gate controls and the answers alike.
2. `stage2.sh` allows exactly one retry, under a new root-owned marker `stage2-retry-started`, only while
   attempt 1's output is present with the archive hash above. Every other check is unchanged. The retry
   runs the **full** gate again, first; if the gate fails, Stage 2 stops and is reported inconclusive with
   no further attempt.

## Why this is not tuning or a silent rerun

The plan says to stop and report the study inconclusive if the offline gate fails, not to tune, and not to
rerun silently. Here the gate did not fail its thresholds; one control could not start for an
infrastructure reason, and no answer outcome is known to anyone. The fix touches only port selection, not
thresholds, trials, timing or scoring. The retry is disclosed here, before it runs, and in the results.
