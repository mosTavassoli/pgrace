# Arm C diagnostic protocol: exclusion timeout

**18 December 2026 · Astra approved · Investigation only.** In outer trial 9
of the amended host gate, all 20 handlers received GO and none replied by the
deadline. Astra counted 16 deadlock detections in JVM A and 13 in JVM B while
checking the booking exclusion constraint. This suggests repeated deadlock
recovery under contention, not a confirmed cause.

Run once, from trial 1, using only the trusted exclusion control and the
existing overlap workload, for at most 300 trials. Stop at the first timeout;
do not reset or launch another trial after it. Use the same 20 callers, two
JVMs, pool sizes, PostgreSQL 17.9 image and settings, 30-second shared
deadline, and three total transaction attempts. Only diagnostics are added.
Do not run sequential checks, other controls, or non-overlap trials in this
investigation. No result from this run counts toward any gate.

Log each caller's attempt number, start, end, duration and SQLSTATE (or no
SQLSTATE) and the duration of each completed trial. On timeout, before
teardown, use a separate database connection to capture `pg_stat_activity`,
`pg_locks`, and `pg_blocking_pids()`. Save the PostgreSQL server log and
thread dumps from both child JVMs. Collect a separately labeled post-deadline
committed snapshot; never score it as a trial result. Record capture times
and failures. Preserve raw evidence outside `target/` with SHA-256 hashes.

Report timing and attempt-count distributions for completed trials,
including callers that reached the cap and any escaped SQLSTATEs. Compare
timeout traces with lock waits, deadlock timing, JVM stacks and barrier
events. If all 300 trials complete without a timeout, the earlier timeout
remains unresolved. Stop for review; do not run the gate, extractor or
collection-isolation probes.
