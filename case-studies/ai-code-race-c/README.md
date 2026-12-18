# Arm C fixture: overlapping room bookings

Local development only. No sample runner or collection command is enabled. The
standalone case study uses published pgrace 0.1.0; it is not part of the root
Maven reactor. `prompt/` is the input skeleton only. Do not send the harness
POM, controls, or this README as model input.

Run the trusted host gate from this directory with `mvn -B "-DarmCGate=true" test`.
It uses a fresh digest-pinned PostgreSQL container per control and dynamically
assigned loopback ports. Two child JVMs share the same database. The recorder
keeps per-caller READY and reply events, committed rows, migration disposition,
and child logs under a fresh `target/gate-*` directory. The controller releases
GO only after all callers have acknowledged readiness. A transport timeout
stops the gate; it is not a booking outcome and the timed-out trial is incomplete.

## Host attempt: 18 December 2026

**Gate not passed.** The ordinary check-then-insert control passed all nine
sequential checks. Its first 64 overlap trials completed; all 64 committed
overlaps across the two instances, with zero completed-trial errors or DB
conflicts. Outer trial 65 recorded 19 READY acknowledgments (caller 1 on B
was missing), no GO and no replies. It timed out. The non-overlap workload and
other three controls did not run. Do not treat 64 completed trials as the
100-trial gate. No timing hooks or reruns were added. Root `mvn -B verify`
passed after Docker Desktop was started.

Raw evidence is local at `target/gate-2026-12-18T05-18-33.736006200Z/`.
Copy it out before running `mvn clean`.

| File | SHA-256 |
|---|---|
| `raw.log` | `6084888677a55955b1dbd4e6195d795a5fea01a58fa01dafd7e1997d520440a0` |
| `unsafe-A.log` | `ba735c7274c8ed4c0ff078afc882fae5789737cb89d78e607fbd3bdc484b60c2` |
| `unsafe-B.log` | `71b646da553b9ff3d4af6848fa098408a5f840e1c57c02cf028924c8af3bfd90` |

Next change, pending approval: log each caller's connect, request-send and
READY failure stage, along with child accept and READY-send events. Stress the
transport independently with trusted no-op handlers before repeating the
unchanged gate. The logs do not establish why the acknowledgment was missing.
Do not change trial counts, overlap thresholds or the control schedule to
address a transport failure. Extraction and collection-isolation preflight
have not started.

## Transport follow-up: 18 December 2026

This was a pre-collection transport redesign following an unexplained timeout.
The [stopped run's raw logs and hashes](evidence/gate-stopped-2026-12-18/) are
preserved outside `target/`. Its 64 historical observations count zero toward
the replacement gate.

The original parent log records 10 READY acknowledgments from A and 9 from B
on outer trial 65. The missing acknowledgment is caller 1 on B. The 19
corresponding handler timeouts in the child logs were at the old GO read.
There is no caller-1 connect, request, or READY-send trace, so the exact
cause of the missing acknowledgment cannot be determined from those logs.
The trial stopped in transport, before the booking service was released.

The harness now connects and handshakes all caller lanes before the first
trial. It reuses ten lanes per child rather than opening a socket per call.
An independent control channel per JVM releases a local latch only after the
coordinator has received all 20 READY acknowledgments. IDs still come from
the pgrace operation and fix the caller-to-JVM route. Trial/caller identities
are checked on READY and reply, and both channels use the same trial deadline.
The request, READY, GO and reply stages are recorded on both sides. No retry
or reconnection is attempted mid-run. Outcome encoding, workload, controls
and gate criteria are unchanged.

`mvn -B "-DarmCStress=true" test` completed **1,000/1,000** outer trials,
**20,000/20,000** checked replies (10,000 per child), and **zero timeouts**
with the same transport and pgrace start gate. The child handlers echoed a
caller identifier; no Spring booking service or database was used. Root
`mvn -B verify` passed. The booking gate was **not rerun**; it awaits review.

Stress logs are local at `target/barrier-2026-12-18T05-24-05.668607Z/`.

| File | SHA-256 |
|---|---|
| `raw.log` | `729d493da5f7184aa4c0ce9fa8e775fb76231e6707140d867a17cea486f3b6d4` |
| `noop-A.log` | `adef5a1152d460073adde911c12ef73a640d14667b9e1699ebe08db8eab6a32c` |
| `noop-B.log` | `7f2a42dfc7123738a71842cf961808c3b2f803bcdda5f23c89099cfed105c77a` |
