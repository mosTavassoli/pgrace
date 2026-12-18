# Arm C pre-collection amendment: exclusion-control deadlock recovery

**18 December 2026 · Astra approved · No answers collected.** The
[full host gate](evidence/gate-rerun-2026-12-18/) failed on the exclusion
control's API behavior. The control had no deadlock recovery.

> In our two-JVM PostgreSQL 17.9 test, the exclusion constraint prevented every committed overlap. However, our implementation without retries exposed 418 deadlock failures across 22 of 100 overlapping-request trials instead of returning the expected domain rejection.

Only the exclusion control changes. On `40P01` or `40001`, retry the complete
transaction after rollback, in a fresh transaction. Allow at most three total
attempts per call, as the plan already permits. Keep translating `23P01` for
`booking_no_overlap` to `RoomUnavailable` after rollback. An escaped deadlock
or serialization failure is still a DB conflict and API mismatch, not a
committed overlap.

The prompt, scoring, acceptance thresholds, harness, workloads, and other
controls are unchanged. The amendment does not pass the gate or authorize a
rerun. If three attempts are insufficient at the next authorized gate, stop
and reassess. Do not silently raise the cap or repeat the gate until it passes.
