# pgrace

[![CI](https://github.com/mosTavassoli/pgrace/actions/workflows/ci.yml/badge.svg?branch=master)](https://github.com/mosTavassoli/pgrace/actions/workflows/ci.yml)
[![Maven Central](https://img.shields.io/maven-central/v/io.github.mostavassoli/pgrace)](https://central.sonatype.com/artifact/io.github.mostavassoli/pgrace)

**Does your code still follow its rules when two requests arrive together?** pgrace races real Java operations against PostgreSQL and checks whether the committed data breaks your business rules.

We randomly selected five of 19 open-source applications. In each, a second AI session reproduced at least one race locally using pgrace. One maintainer has accepted a finding, committed a fix and published a security advisory; the fix is not in a release yet. [See the results and their limits](#tried-on-real-projects), or [try it on your project](skills/race-hunter/README.md).

The classic bug: code reads the stock, checks it, then writes `stock - 1`. Run one request at a time and it is correct. Run 20 at once and several can read stock 1, all succeed, and all write 0. You end up with many reservations and stock 0, so a check on stock alone passes. pgrace checks the committed data instead: exactly one success, exactly one reservation, stock 0.

**Trying pgrace?** I'm looking for 3 people to test it on one real operation (15 minutes, 3 questions): [join the discussion](https://github.com/mosTavassoli/pgrace/discussions/1).

## Quickstart

### Add pgrace to your test dependencies

pgrace is on Maven Central. It needs Java 21 and has no runtime dependencies. Your tests need a disposable PostgreSQL database, for example with Testcontainers.

Maven (`pom.xml`):

```xml
<dependency>
    <groupId>io.github.mostavassoli</groupId>
    <artifactId>pgrace</artifactId>
    <version>0.2.0</version>
    <scope>test</scope>
</dependency>
```

Gradle (`build.gradle.kts`):

```kotlin
dependencies {
    testImplementation("io.github.mostavassoli:pgrace:0.2.0")
}
```

### Race a Spring service

Point your Spring test at a disposable PostgreSQL database. See [`ReservationRaceTest.java`](pgrace-spring-example/src/test/java/io/github/mostavassoli/pgrace/springexample/ReservationRaceTest.java) for the full Spring Boot + JPA test and its Testcontainers setup with `@ServiceConnection`.

```java
@SpringBootTest(properties = "spring.datasource.hikari.maximum-pool-size=20")
class ReservationRaceTest {
    @Autowired DataSource dataSource;
    @Autowired ReservationService service;

    @Test
    void oneItemCanOnlyBeReservedOnce() {
        PgRace.on(dataSource)
            .reset("UPDATE item SET stock = 1 WHERE id = 1; DELETE FROM reservation")
            .race(20, () -> service.reserveAtomic(1))
            .expectSuccesses(1)
            .rejectsWith(SoldOutException.class)
            .invariant("stock is 0", "SELECT stock = 0 FROM item WHERE id = 1")
            .invariant("exactly one reservation", "SELECT count(*) = 1 FROM reservation")
            .checkPoolCapacity()
            .trials(20)
            .run()
            .assertNoViolations();
    }
}
```

Put `@Transactional` on the service, not on the test class or method. A test transaction belongs to the test thread. The race workers do not share it, and uncommitted setup may be invisible to them.

### What a failure looks like

The default build runs the atomic test and skips the naive demo. Run the demo from the repository root to print its report:

```sh
mvn -pl pgrace-spring-example -am "-Dtest=ReservationRaceTest#demoNaiveReservationRace" "-Dsurefire.failIfNoSpecifiedTests=false" "-Dpgrace.demo=true" test
```

The demo prints what happened and fails if any trial has an error. It does not require a violation.

Here is the report from one run. In the first failing trial, stock reached zero, but all 20 reservations succeeded.

```text
VIOLATED in 20 of 20 trials. Error trials: 0.

First failing trial: 1
  Successful: 20 (expected 1)
  Rejected: 0
  DB conflicts: 0
  Errors: 0

  PASS  stock is 0
  FAIL  exactly one reservation
```

## 30-second JDBC example

```java
RaceReport report = PgRace.on(dataSource)
    .reset("UPDATE item SET stock = 1 WHERE id = 1; DELETE FROM reservation")
    .race(20, () -> shop.reserve(1))
    .expectSuccesses(1)
    .rejectsWith(SoldOut.class)
    .invariant("stock is 0", "SELECT stock = 0 FROM item WHERE id = 1")
    .invariant("exactly one reservation", "SELECT count(*) = 1 FROM reservation")
    .checkPoolCapacity()
    .trials(100)
    .run();
report.assertNoViolations();
```

`PgRace` and `RaceReport` are in `io.github.mostavassoli.pgrace`. The library only needs the JDK. `assertNoViolations()` throws `AssertionError`, so it works with any test framework. Run `mvn verify` with Java 21 and Docker to build and test the library and examples.

## How a trial runs

- Use a disposable database. If you supply reset SQL, it is committed on a separate connection before each trial. Multiple statements are allowed. Leave transaction control to pgrace.
- Every worker reaches the start gate before release. Borrow connections inside the operation, after release. Use a pool with at least as many connections as workers; a smaller pool can serialize the race. Add `checkPoolCapacity()` to abort the run in that case.
- Each operation owns its transaction and returns or throws only after commit or rollback. In Spring, do not put `@Transactional` on the test class or method. The transaction is bound to the test thread, not the workers, and uncommitted setup may be invisible to them.
- An operation either succeeds, throws a declared business rejection, hits a database conflict (`40P01` or `40001` anywhere in its cause chain), or errors. Conflicts take precedence. `rejectsWith` matches only the top-level exception, not its causes. Spring and other frameworks may wrap your exception; declare the wrapper or unwrap it in the operation.
- After all workers finish, each invariant runs on a fresh connection. Use a read-only query that returns one row with one non-null SQL boolean. `false` or a success-count mismatch is a violation unless the trial also had an error. Unexpected operation exceptions, SQL errors, and malformed results are errors. The report counts violated trials and error trials separately. `assertNoViolations()` fails on either.
- The default is one trial with a 30-second timeout. Set `trialTimeout(Duration)` to change it. An abort throws `RaceAbortedError`, an `AssertionError` with the completed trials in `partialReport()`. On timeout, pgrace requests interruption but cannot force operations to stop. It never starts another trial after a timeout; do not reuse that test data until the operations have stopped.

The start gate improves the chance of overlap. It cannot guarantee that SQL overlaps or that a bug shows up. A pass means no violation was seen, not that none can happen.

### What pgrace can miss

pgrace lines up when operations start, not when they reach the risky query. It works best when all workers run the same operation. If one operation does more work before its check than the other, one can finish before the other reads, in every trial. For example, a "pay" that runs several lookups first may never overlap with a quick "cancel", so a real bug between them passes. More trials do not fix this. For such cases, make both operations wait for each other after the read with your own barrier, as in `forcedRaceIsAlwaysReported` in [`ShopTest.java`](pgrace-example/src/test/java/io/github/mostavassoli/pgrace/example/ShopTest.java).

## Stricter checks

Added in 0.2.0. See the [changelog](CHANGELOG.md) before upgrading from 0.1.0.

```java
PgRace.on(dataSource)
    .reset("UPDATE item SET stock = 1 WHERE id = 1; DELETE FROM reservation")
    .race(20, () -> shop.reserve(1))
    .rejectsWith(SoldOut.class)
    .expectSuccesses(1)
    .expectRejections(19)   // the other callers must see SoldOut
    .expectDbConflicts(0)   // and never a deadlock or serialization failure
    .checkPoolCapacity()    // abort if the pool cannot give each worker a connection
    .invariant("exactly one reservation", "SELECT count(*) = 1 FROM reservation")
    .trials(20)
    .run()
    .assertNoViolations();
```

- `checkPoolCapacity()` holds one PostgreSQL session per worker at the same time, once, before the first trial. With a pool of 1, the naive shop passes every trial because the operations run one after another. The check aborts that run instead. It only helps if your operations use the same `DataSource`, and it does not prove that any SQL overlapped.
- `expectRejections` and `expectDbConflicts` fail the trial if the count differs. `expectAtLeastSuccesses` fails it if fewer operations succeed. They are not checked in a trial where an operation errored. `run()` rejects impossible combinations before touching the database, including a positive `expectRejections` without `rejectsWith`.
- A passing report shows outcome totals, how many trials had no success (if any), and whether pool capacity was checked. Print the report to see them; `assertNoViolations()` is silent on a pass.
- A run with errors and no violations starts with `ERROR`.
- Invariants run in a read-only transaction that is rolled back. An invariant that writes, or uses `SELECT ... FOR UPDATE`, is an error. This guards against mistakes, not hostile SQL: a statement such as `COMMIT` inside the invariant can still escape it. The `DataSource` must return a separate connection each time, not one shared connection.

The reasons, rejected ideas and review findings are in [`openspec/`](openspec/README.md).

## Tried on real projects

**AI suspects. pgrace proves.** We gave an AI [one written skill](skills/race-hunter/README.md) and pgrace. We wrote down the rules before
randomly selecting five of 19 open-source applications.

| | Result |
|---|---|
| Projects with at least one race that a second AI session reproduced | 5 of 5 |
| Findings worth keeping | 13 |
| Findings that turned out to be limits the project already accepts | 2 |
| Violations of these 13 in the same tests once a working lock was added | 0 |

Finding the suspicious code was the AI's work. pgrace ran the operations together and checked the committed rows.

These are local results, and they do not show how often the bugs happen in real use. One maintainer has accepted a finding, committed a fix and published a security advisory. The fix is not in a release yet, and the other findings are not confirmed. The project
names stay private until the maintainers agree or a fix is released. For one project, we changed who does the second check after seeing its first result; without that
project it is 4 of 4. Some findings need a non-default setting, some tests called the project's classes directly, and two rules can also be
broken without a race in another way.

Four earlier reports, not part of this draw, are public: [YAS](https://github.com/nashtech-garage/yas/issues/1614),
[alf.io](https://github.com/alfio-event/alf.io/issues/1561),
[Urlaubsverwaltung](https://github.com/urlaubsverwaltung/urlaubsverwaltung/issues/7258) and
[OpenOLAT](https://github.com/OpenOLAT/OpenOLAT/issues/114).

## Measurement results

Each run used 20 operations per trial and 100 trials per shop.

| Metric | [Windows rerun](results/detection-2026-12-15T045555-196-85c0d250-windows.md) | [Linux GitHub runner](results/detection-2026-12-15T040232-132-e791945d-linux.md) |
| --- | --- | --- |
| Naive: violated trials | 99/100 | 98/100 |
| Naive: error trials | 0/100 | 0/100 |
| Fixed: violated trials | 0/100 | 0/100 |
| Fixed: error trials | 0/100 | 0/100 |
| PLAN targets | Both met | Both met |

The Linux report is the original artifact from [GitHub Actions run 49459748533](https://github.com/mosTavassoli/pgrace/actions/runs/49459748533). The naive shop averaged 11.31 successful operations per trial on Linux (1,131 total) versus 18.13 on the Windows rerun (1,813 total).

These are results from one machine per platform. We do not know why one naive trial on Windows and two on Linux were clean. A pass means no violation was seen, not that none can happen.

The [first Windows run](results/detection-2026-12-15-windows.md) also reported 99/100 violated trials for the naive shop and 0/100 for the fixed shop. It used the original harness, before violations and errors were counted separately.

Run `mvn -Pmeasure verify` from the repository root to measure locally. Each run writes a new results file. The default `mvn verify` does not run the measurement.

## Case studies

Case studies using pgrace, with plans committed before the runs.

- [Concurrent Spring Batch launches](results/case-studies/spring-batch/RESULTS.md) (Spring Batch 6.1.0, PostgreSQL 17.9, one machine): 20 launches of the same job per trial, 100 trials. Every trial had exactly one winner, one job instance and one completed execution; no duplicate execution was seen. All 1,900 losing launches failed with a PostgreSQL serialization failure (`40001`), not with Spring Batch's documented rejections, so test how your code handles both. [Copyable test](case-studies/spring-batch/README.md).
- AI-written PostgreSQL services: [stock reservations (Arm A)](results/ai-code-race/RESULTS.md), [stock without the explicit concurrency sentence (Arm B)](results/ai-code-race-b/RESULTS.md), and [room bookings across two JVMs (Arm C)](case-studies/ai-code-race-c/RESULTS-2026-12-20.md).
