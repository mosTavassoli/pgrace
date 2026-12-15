# pgrace: plan (written 2026-12-14, before any code)

## One sentence
An Apache-2.0 JUnit library that repeatedly races real application operations against PostgreSQL and checks
whether the committed data breaks your business rules.

## The problem
Code that reads, checks, then writes (`SELECT stock` → `if stock > 0` → `UPDATE`) passes every normal test,
because normal tests send one request at a time. Under real traffic two requests overlap and both win:
overselling, double spending, lost updates. AI coding agents write this pattern often. Today developers
copy the same ~40 lines (thread pool, latch, retries, cleanup, SQL check) into each test by hand.

## Who it is for
Java developers with PostgreSQL and Testcontainers who want a race test next to their existing integration tests.

## What it does (first version)
For each trial:
1. **Reset** the data with your SQL, committed on its own connection before the trial starts.
   (Reset by code callback is deferred; SQL is enough for v1.)
2. **Race**: run your operation N times, all released at the same moment.
3. **Check** the committed data with your SQL invariant (for example "stock is never below 0"),
   read on a fresh connection after all operations finished.
Repeat for many trials and report honestly: `VIOLATED in 87 of 100 trials` or
`No violation seen in 100 trials (this is not proof that none can happen)`.

Sketch of the API (may change while building):

```java
RaceReport report = PgRace.on(dataSource)
    .reset("UPDATE item SET stock = 1 WHERE id = 1; DELETE FROM reservation")
    .race(20, () -> shop.reserve(1))
    .expectSuccesses(1)                       // exactly one operation may succeed
    .invariant("stock is 0", "SELECT stock = 0 FROM item WHERE id = 1")
    .invariant("exactly one reservation", "SELECT count(*) = 1 FROM reservation")
    .trials(100)
    .run();
report.assertNoViolations();   // fails the JUnit test with the evidence
```

The invariants must rule out the "reject everything" bug too, not only overselling: that is why the example
checks exactly one success, exactly one reservation and final stock 0, not just "stock >= 0".

## Execution contract (what pgrace owns, so users don't get it wrong)
- **Start gate:** all N workers are created and ready before any is released. This raises the chance of
  overlapping SQL; it does not guarantee it. Workers acquire DB connections only after the gate.
- **Pool:** if the DataSource's pool size is known and smaller than N, warn (the race is then partly serialized).
- **Transactions:** each operation is called once per worker and must own its transaction: it returns only after
  commit or rollback. Docs warn about Spring's thread-bound test transactions (`@Transactional` on the test
  class hides the race and the commits).
- **Outcomes per operation:** `SUCCESS` (returned normally), `REJECTED` (threw an exception type the user declares
  as an expected business rejection), `DB_CONFLICT` (deadlock `40P01` or serialization failure `40001`, counted
  separately), `ERROR` (anything else). Any `ERROR` fails the run, whatever the invariants say.
- **Invariants:** each is SQL returning exactly one non-null boolean, read on a fresh connection after all
  workers have finished. Anything else (no row, null, several rows) is an error, not a pass.
- **Timeouts:** each trial is bounded. If workers do not finish, the run aborts and reports it; pgrace never
  resets data while operations may still be running.
- **Report:** per trial: outcome counts and which invariants failed; overall: violated trials / total, plus the
  first failing trial in full (counts, invariant results). A pass says "no violation seen in N trials", never "safe".

## What we do NOT build
- A general concurrency framework (async-test-lib does that).
- A scheduler or a PostgreSQL proxy (PgLoom does that).
- AI agents, MCP servers, IDE plugins, dashboards, a config language.
- Other databases.

## How we know it works (expectations written before running)
An `example` module with a small "reserve stock" service in two versions, both on real PostgreSQL (Testcontainers):
- **Naive** (typical AI version: SELECT, check, UPDATE): target **more than 50 of 100** violated trials on each
  platform. Exactly 50 or fewer = target missed.
- **Fixed** (atomic `UPDATE ... WHERE stock > 0` or `SELECT ... FOR UPDATE`): **0** violated trials and **0**
  unexpected errors in 100.
20 operations per trial, 100 trials per version, on Windows and on Linux CI. Recorded with each result: pgrace
commit, PostgreSQL version, pool size, isolation level, Java version, OS and CPU count. Every outcome is
published, including failed, incomplete or aborted trials. If the target is missed, we say so and improve or stop.
The detection rate is a measurement, kept separate from the build: `mvn verify` tests are deterministic (they
check pgrace's own logic and that the fixed version never violates), not "the naive version must be caught".

## Milestones
1. Library + example + tests, `mvn verify` green. (target: 10–15 h)
2. Detection-rate run, results written down with versions and settings.
3. Short public write-up, then find **3 developers** who try it on their own code. Adoption first; money later.

## Rules (same as streamjack)
- Disposable test databases only. No real data or credentials.
- Claims must match the evidence, including bad numbers.
- Nothing public (GitHub repo, posts) without the owner's OK.

## v1 deviations — 2026-12-15

- The pool-size warning is deferred. Size the pool for the worker count yourself.
- After the first Windows run, the harness was changed to count business violations separately from errors, preserve completed trials on abort, and write a new evidence file per run before surfacing a failure. The original targets above are unchanged; a run with error trials cannot meet the target for either shop.
