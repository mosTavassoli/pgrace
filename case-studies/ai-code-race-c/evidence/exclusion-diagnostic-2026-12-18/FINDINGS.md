# Exclusion timeout investigation: 18 December 2026

The [precommitted diagnostic](../../DIAGNOSTIC-2026-12-18.md) ran once on
`e527e55` and stopped on outer trial 1 at the 30-second deadline. No callers
replied. There are **zero completed trials** and no completed-trial timing,
attempt counts, or API results to report. Nothing counts toward a gate.

The coordinator sent GO about 65 ms after trial start. The post-deadline
`pg_stat_activity` sample showed all 20 booking inserts waiting on
transaction-ID locks. `pg_blocking_pids()` showed backends 82 and 83
blocking each other, with the other 18 blocked by 83. Both `jstack` commands
finished before teardown; all 20 application handlers were in PostgreSQL
driver reads. PostgreSQL logged 31 exclusion-check deadlocks before capture
started and two more during capture. Median time between server deadlock
messages was 1.002 seconds; `deadlock_timeout` was 1,000 ms. This points to
PostgreSQL lock waits and repeated deadlock recovery, not delayed barrier
release or a JVM-local stall, in this diagnostic reproduction. It supports
the same explanation for historical trial 9 without retroactively proving it.

At the capture-start cutoff, 11 callers had started attempt 3 and nine had
started attempt 2. None had completed attempt 3 or returned an exhausted
retry. All 31 finished attempts ended with `40P01`; attempt duration
min/median/max was 1.292/16.310/21.059 seconds. Two more callers started
attempt 3 before teardown; their third attempts also did not finish in the
trace. These are measurements from an incomplete trial, not a distribution
over completed trials.

The separate post-deadline read saw zero committed bookings about 60 ms
after capture began. It is not a trial result. The standalone `pg_locks`
query failed because its `ORDER BY` included `transactionid` (type `xid`
has no ordering operator). The error is preserved alongside successful
activity, blocker, server-log, snapshot and JVM captures in
[`raw-evidence.zip`](raw-evidence.zip), with [SHA-256 hashes](SHA256SUMS).
No diagnostic rerun or corrective change followed. Root `mvn -B verify`
passed. No gate, extractor or collection-isolation work ran.
