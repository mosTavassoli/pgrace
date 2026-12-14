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
1. **Reset** the data (your SQL or your code), committed before the trial starts.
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
    .invariant("stock never below 0", "SELECT stock >= 0 FROM item WHERE id = 1")
    .invariant("at most one reservation", "SELECT count(*) <= 1 FROM reservation")
    .trials(100)
    .run();
report.assertNoViolations();   // fails the JUnit test with the evidence
```

## What we do NOT build
- A general concurrency framework (async-test-lib does that).
- A scheduler or a PostgreSQL proxy (PgLoom does that).
- AI agents, MCP servers, IDE plugins, dashboards, a config language.
- Other databases.

## How we know it works (expectations written before running)
An `example` module with a small "reserve stock" service in two versions, both on real PostgreSQL (Testcontainers):
- **Naive** (typical AI version: SELECT, check, UPDATE): we expect pgrace to report violations in **most** trials.
- **Fixed** (atomic `UPDATE ... WHERE stock > 0` or `SELECT ... FOR UPDATE`): we expect **0** violations.
We run each 100 times (20 operations per trial) on Windows and on Linux CI and publish the real detection rate,
whatever it is. If the naive version is caught in fewer than 50% of trials, we say so and improve or stop.

## Milestones
1. Library + example + tests, `mvn verify` green. (target: 10–15 h)
2. Detection-rate run, results written down with versions and settings.
3. Short public write-up, then find **3 developers** who try it on their own code. Adoption first; money later.

## Rules (same as streamjack)
- Disposable test databases only. No real data or credentials.
- Claims must match the evidence, including bad numbers.
- Nothing public (GitHub repo, posts) without the owner's OK.
