# Design

## Context

See proposal.md for the problem. pgrace never sees the application's connections: it gets a data source for reset and
invariants, and calls the operation as a callback. The library has no runtime dependencies, and PLAN.md rules out a
scheduler or a PostgreSQL proxy.

## Goals / Non-Goals

**Goals:** stop a run that cannot race, let users say what callers must see, and keep the public API compatible.

**Non-Goals:** proving that SQL overlapped, detecting races in other JVMs, or running untrusted SQL safely.

## Decisions

### Borrow connections up front instead of wrapping the data source
The first idea was a wrapper that records peak connections in use. It was dropped after a review by GPT-6.3 Astra: it
is awkward to wire into Spring, cannot see other JVMs, and would flag correct code that uses an application lock.

Two alternatives were tested on a simulated store with a pool of 1 and did not catch the bug. Expected counts alone
passed, because the operations gave exactly 1 success and 19 rejections. Overlap of the callbacks was present in all 50
trials, because workers waiting for a connection still count as running.

### Compare PostgreSQL sessions, not connection objects
The first version counted connection objects. Spring's `LazyConnectionDataSourceProxy` over a pool of 1 passed it. The
check now opens a transaction on each connection and compares `pg_backend_pid()`.

### Keep the check opt-in
A run may use a different data source from the one its operations use, and the check would then say nothing useful. Reports say when the check was not made.

### Show zero successes, do not fail on them
"Everyone is rejected because stock is 0" is a valid test. Users who need progress can set a minimum.

### Report expected counts as invariant results
Adding components to the public `TrialResult` record would break its constructor.

### Set read-only with SQL
`SET TRANSACTION READ ONLY` is used because drivers and pools may ignore the JDBC read-only flag.

## What reviews found

GPT-6.2 Sol reviewed the first two commits. Both verdicts were "merge after fixes".

- Round 1 (`1c51999`): lazy and shared connections fooled the pool check; connections stayed borrowed after a timeout;
  close failures were ignored; invariant cleanup was not guaranteed; impossible expectations still ran. Fixed in
  `ef10b45`.
- Round 2 (`ef10b45`): slow cleanup could block the caller past the time limit; the check could borrow again after being
  abandoned; cleanup errors could replace the original error; some tests depended on timing or passed without their fix.
  Fixed in `5d550c4`, which was not reviewed again.

Two round 1 findings that Sol rated as blockers were documented instead of fixed:

- An invariant containing `COMMIT` can write. Invariants are the user's own test SQL on a disposable database, and
  blocking this needs a PostgreSQL parser. Four multi-statement variants were tested and all were reported as errors.
- An invariant can roll back the caller's open transaction on a shared connection. A race needs separate connections,
  and reset already commits on whatever connection it gets.

## Risks / Trade-offs

- [Operations use another data source] -> The check does not help. Documented.
- [The check passes but the SQL does not overlap] -> A pass still says it is not proof.
- [`assertNoViolations()` is silent on a pass] -> The "not checked" note is only seen if the report is printed.
- [Existing invariants that write or lock rows now fail] -> Marked as a behavior change in the README.
- [A late connection fails to close after the check was abandoned] -> Not reported, because the run has already ended.
