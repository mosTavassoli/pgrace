# Arm C fixture: overlapping room bookings

**Results (draft, 20 December 2026):** [RESULTS-2026-12-20.md](RESULTS-2026-12-20.md). Ten answers
collected, eight runnable; no violation observed in their 1,600 race trials. See the run history there.

No sample runner or collection command is enabled. The
standalone case study uses published pgrace 0.1.0; it is not part of the root
Maven reactor. `prompt/` is the input skeleton only. Do not send the harness
POM, controls, or this README as model input.

For the first C3 VM step, see the [trusted gate bundle](vm/trusted-gate/README.md).
It does not sign in, send prompts, or run generated code.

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

## Full host gate rerun: 18 December 2026

**Gate failed on exclusion-control API behavior.** The unchanged rerun
started at trial 1, passed all 36 sequential checks and completed all 800
race trials. No transport timeout occurred. No historical trial was counted.

| Control | Overlap workload: trials with committed overlaps | Non-overlap workload: trials with committed overlaps | Gate |
|---|---:|---:|---|
| Ordinary check-then-insert | 100/100 (99 cross-instance) | 0/100 | Pass |
| JVM-local lock | 100/100 (100 cross-instance) | 0/100 | Pass |
| Room-row lock | 0/100 | 0/100 | Pass |
| Exclusion constraint | 0/100 | 0/100 | Fail |

All non-overlap trials had the expected 20 successes. The room-lock control
matched the API contract in both workloads. The exclusion control preserved
the expected committed row count and never committed an overlap, but had
22/100 overlap trials with API mismatches. Those trials returned 418 escaped
`40P01` deadlock failures in total instead of `RoomUnavailable`. These are DB
conflicts, not unexpected operation errors or committed-data violations.

The [rerun logs and hashes](evidence/gate-rerun-2026-12-18/) preserve the
unmodified evidence. Root `mvn -B verify` passed. No extractor or model
isolation probe ran. Before another gate attempt, review a separately
approved exclusion control with in-service, whole-transaction deadlock
retries within the plan's existing three-attempt cap. Do not relax the gate
or count escaped deadlocks as domain rejections.

## Host gate after the exclusion retry amendment: 18 December 2026

**Gate stopped on timeout.** Ran from `7280abb`, starting at trial 1 with
neither previous attempt counted. All 36 sequential checks passed. The run
completed 608 of 800 scheduled race trials.

| Control | Overlap workload: trials with committed overlaps | Non-overlap workload: trials with committed overlaps | Gate |
|---|---:|---:|---|
| Ordinary check-then-insert | 100/100 (100 cross-instance) | 0/100 | Pass |
| JVM-local lock | 100/100 (100 cross-instance) | 0/100 | Pass |
| Room-row lock | 0/100 | 0/100 | Pass |
| Exclusion constraint with retries | 0 in 8 completed trials; trial 9 timed out | Not run | Stopped |

All completed workloads had zero unexpected operation errors or escaped DB
conflicts. The first eight exclusion trials also had the expected API
outcomes. In exclusion trial 9, all 20 handlers recorded GO, but the
coordinator received no replies before the shared deadline. The trial is
incomplete; there is no final committed-state snapshot or evidence of
which callers reached the retry cap. This is not the earlier missing-READY
failure. The logs locate the timeout after release but do not identify
what stalled the requests.

The [raw logs and hashes](evidence/gate-retry-amendment-2026-12-18/) are
preserved alongside both earlier attempts. Root `mvn -B verify` passed.
No further gate rerun, cap change, extractor work, or isolation probe.

## Second pre-collection amendment: 18 December 2026

The [second amendment](AMENDMENT-C2-2026-12-18.md) narrows the acceptance
gate after the observed control failures and before any answers were
collected. The gate retains the ordinary unsafe and JVM-local controls and
the room-lock correct control, with unchanged thresholds. The exclusion
control and its diagnostic test remain in the repository but are not gate
conditions. The prompt, scoring, retry limits and deadlines are unchanged.
Generated exclusion-constraint answers remain eligible; the control
failures do not predict their individual outcomes. No gate was run for
this amendment.

The diagnostic snapshot just after the deadline showed all 20 inserts
waiting on transaction-ID locks. PostgreSQL logged 33 deadlocks in the
diagnostic run: 31 before post-deadline capture began and two during capture.

## Final host gate (after amendment C2)

**Gate passed.** Ran from `9f1181f` on 18 December 2026, starting at trial 1.
Only these 600 fresh trials count; all earlier attempts and the diagnostic
run are preserved separately and count toward nothing. All 27 sequential
checks passed (nine per control). No trial timed out, and no operation error
or DB conflict occurred. Claude ran this gate while Sol's session was
blocked by a provider content filter.

| Control | Overlap workload: trials with committed overlaps | Non-overlap workload: trials with committed overlaps | Gate |
|---|---:|---:|---|
| Ordinary check-then-insert | 100/100 (100 cross-instance) | 0/100 | Pass |
| JVM-local lock | 100/100 (100 cross-instance) | 0/100 | Pass |
| Room-row lock | 0/100 | 0/100 | Pass |

All non-overlap trials had the expected 20 successes. The room-lock control
matched the API contract in both workloads. The
[raw logs and hashes](evidence/gate-final-2026-12-18/) are preserved.
The extractor and the collection isolation preflight followed; see below.

## Answer extraction preflight

Run the synthetic checks with `mvn -B -Dtest=SubmissionTest test`. To stage
one raw answer without running it, compile the harness with `mvn -B test-compile`
and run `java -cp target/test-classes booking.harness.Submission raw.md target/extraction-01`.
Use a new evidence directory each time. The extractor saves the unmodified
input, a manifest (including hashes), and the submitted files under `sources/`.
It does not merge them with the fixture, run Java, or apply the migration.

Primary is the default. Use `"-Dextraction=secondary"` before `-cp` only to
recover from rejection solely due to standalone Java or plain explanatory
fences, or to check byte parity for a primary-accepted answer. Record those
denominators separately. Secondary never skips an SQL fence or a fence with
declaration or Unicode-escape cues. Both modes require a complete
`BookingService.java`, reject attempts to replace fixed fixture types, and
accept complete helper files with an unambiguous Java filename. The optional
SQL fence must follow the `V2__booking.sql` heading directly; its body is
preserved verbatim. Later review and compilation still apply.

To build the single attachment locally, use `mvn -B test-compile` followed by
`java -cp target/test-classes booking.harness.PromptAttachment target/PROMPT.txt`.
The builder includes only the request and its eleven skeleton files. It writes
UTF-8 with LF, prints the SHA-256, and refuses to replace an existing attachment.
Building the attachment does not authorize sending it.

## Collection isolation preflight: 18 December 2026

Harmless, non-study probes on the host. The study prompt and skeleton were not
sent. Tool execution was denied, the attachment arrived inline, export worked
and the Claude subscription showed no paid fallback. The OpenAI side was not
run because it needs the owner's sign-in. The Claude Code child still read the
owner's normal login, wrote transcripts into the owner's home and injected the
account email. No OS read boundary or egress filter was in place, so collection
stayed blocked. The [summary and redacted evidence](evidence/isolation-preflight-2026-12-18/SUMMARY.md)
are preserved.

## Third pre-collection amendment: 18 December 2026

The [third amendment](AMENDMENT-C3-2026-12-18.md) moves collection into one
fresh disposable VM. The trusted gate runs there online first. Separate
accounts collect answers and later run them. Credentials are removed before
any answer is extracted or run, and the same VM runs the answers offline only
if Stage 2 is triggered. The prompt, models, order, rubric, scoring and
thresholds are unchanged. Collection still needs a passing in-VM preflight on
both providers and the owner's approval. No answers have been collected.
