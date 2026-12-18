# Arm C second pre-collection amendment: narrow the control gate

**18 December 2026 · Astra approved option (b) · No answers collected.**
We narrowed the acceptance gate after observing control failures and before
collecting any Arm C answers. The exclusion control is no longer an
acceptance condition. The room-lock control remains the correct control.
The ordinary unsafe and JVM-local controls and all remaining thresholds
are unchanged. Keep the exclusion control and diagnostic test as evidence
and investigation tools. This amendment does not authorize a gate run.

**Astra's observation, with the approved timing correction:**

> Under our 20-caller overlapping-booking workload, the PostgreSQL 17.9 exclusion-constraint control with bounded retries timed out before any caller returned. Just after the deadline, all 20 inserts were waiting on transaction-ID locks. PostgreSQL logged 33 deadlocks in the diagnostic run: 31 before post-deadline capture began and two during capture. The immediate post-deadline snapshot contained no committed bookings. This demonstrates a progress problem in our implementation and workload, not a general limitation of exclusion constraints.

The [diagnostic evidence](evidence/exclusion-diagnostic-2026-12-18/FINDINGS.md)
records the capture times. The committed snapshot was not a trial result.

The model prompt is unchanged. Generated answers that use an exclusion
constraint remain eligible under the same scoring, retry limits, and
deadlines as all other answers. The control evidence does not predict
individual answers' outcomes.
