# pgrace

pgrace races real Java operations against PostgreSQL and checks whether the committed data breaks your business rules.

## 30-second example

```java
RaceReport report = PgRace.on(dataSource)
    .reset("UPDATE item SET stock = 1 WHERE id = 1; DELETE FROM reservation")
    .race(20, () -> shop.reserve(1))
    .expectSuccesses(1)
    .rejectsWith(SoldOut.class)
    .invariant("stock is 0", "SELECT stock = 0 FROM item WHERE id = 1")
    .invariant("exactly one reservation", "SELECT count(*) = 1 FROM reservation")
    .trials(100)
    .run();
report.assertNoViolations();
```

`PgRace` and `RaceReport` are in `io.github.mostavassoli.pgrace`. The library only needs the JDK. `assertNoViolations()` throws `AssertionError`, so it works with any test framework. Run `mvn verify` with Java 21 and Docker to build and test both modules.

## How a trial runs

- Use a disposable database. If you supply reset SQL, it is committed on a separate connection before each trial. Multiple statements are allowed. Leave transaction control to pgrace.
- Every worker reaches the start gate before release. Borrow connections inside the operation, after release. Use a pool with at least as many connections as workers; a smaller pool can serialize the race. pgrace does not inspect pool size.
- Each operation owns its transaction and returns or throws only after commit or rollback. In Spring, do not put `@Transactional` on the test class or method. The transaction is bound to the test thread, not the workers, and uncommitted setup may be invisible to them.
- An operation either succeeds, throws a declared business rejection, hits a database conflict (`40P01` or `40001` anywhere in its cause chain), or errors. Conflicts take precedence over business rejections. An unexpected error makes the trial fail even if all invariants pass.
- After all workers finish, each invariant runs on a fresh connection. Use a read-only query that returns one row with one non-null SQL boolean. `false` fails the trial. SQL errors and malformed results also fail it.
- The default is one trial with a 30-second timeout. Set `trialTimeout(Duration)` to change it. A timeout aborts the run with an `AssertionError`. pgrace requests interruption but cannot force operations to stop. It never starts another trial after a timeout; do not reuse that test data until the operations have stopped.

The start gate improves the chance of overlap. It cannot guarantee that SQL overlaps or that a bug shows up. A pass means no violation was seen, not that none can happen.

## Windows measurement

On December 15, 2026, each shop ran 20 operations per trial for 100 trials. The naive shop violated a rule in **99/100 trials**, meeting the target of more than 50. The fixed shop had **0/100 violated trials and 0 unexpected errors**, meeting its target.

See the [full results](results/detection-2026-12-15-windows.md) for outcome counts, timing, and settings. Run `mvn -Pmeasure verify` from the repository root to measure locally. The default `mvn verify` does not run the measurement.
