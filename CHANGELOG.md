# Changelog

## 0.3.0

**Added**

- `race(op1, op2, ...)` runs different operations at the same time, one worker for each, for example "pay" and "cancel".
- `spreadStarts(maxDelay)` also tries different start times. This can find a race that a common start misses because one operation does more
  work before its risky read. Every second trial delays one of the two operations by up to `maxDelay`, so choose about the duration of the
  slower one and use many trials. It is opt-in, for exactly two workers. A pass is still not proof.

Existing public methods, records and reports are unchanged. The reasons, measurements and limits are in
[`openspec/`](openspec/changes/archive/2026-12-29-spread-starts/design.md).

## 0.2.1

**Added**

- pgrace works on Java 17. Before, it needed Java 21.
- Failing and aborted runs can end with a hint about a likely setup mistake: an open Spring transaction on the test thread, a pool that may be
  too small, an exception that was not declared with `rejectsWith`, or a missing `reset`. Hints do not change the result of a run. Code
  that compares the whole report text may need a change.

## 0.2.0

**Behavior changes**

- Invariants run in a read-only transaction that is rolled back. An invariant that writes, or uses
  `SELECT ... FOR UPDATE`, is now an error. Before, an invariant could change the data it was checking and pass.
- Report text changed. A run with errors and no violations starts with `ERROR` instead of `VIOLATED in 0`. Passing
  reports have extra lines. Check any code that parses reports.

**Added**

- `checkPoolCapacity()`: before the first trial, checks that the data source can give each worker its own PostgreSQL
  session at the same time, and aborts the run if it cannot. In 0.1.0, a pool smaller than the worker count could hide a
  race without any notice. The check is opt-in and only helps if your operations use the same `DataSource`.
- `expectRejections(n)`, `expectDbConflicts(n)` and `expectAtLeastSuccesses(n)`. Impossible combinations are rejected
  before touching the database.
- Passing reports show outcome totals, how many trials had no success (if any), and whether pool capacity was checked.
  Print the report to see them; `assertNoViolations()` is silent on a pass.

**Fixed**

- `TrialResult.status()` no longer throws a `NullPointerException` when an outcome count is missing.
- Invariants always roll back and return their connection. If cleanup also fails, both errors are reported.

Existing public methods and record components are unchanged. The reasons and review findings are in
[`openspec/`](openspec/changes/archive/2026-12-23-stop-silent-passes/design.md).

## 0.1.0

First release.
