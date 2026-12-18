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
| `raw.log` | `6084888677a55955b1dbd4e6195d795a5fea01a58fa01daf7e1997d520440a0` |
| `unsafe-A.log` | `ba735c7274c8ed4c0ff078afc882fae5789737cb89d78e607fbd3bdc484b60c2` |
| `unsafe-B.log` | `71b646da553b9ff3d4af6848fa098408a5f840e1c57c02cf028924c8af3bfd90` |

Next change, pending approval: log each caller's connect, request-send and
READY failure stage, along with child accept and READY-send events. Stress the
transport independently with trusted no-op handlers before repeating the
unchanged gate. The logs do not establish why the acknowledgment was missing.
Do not change trial counts, overlap thresholds or the control schedule to
address a transport failure. Extraction and collection-isolation preflight
have not started.
