# Guide

The [README](../README.md) has the shortest test. This page has the details.

## Test dependencies

pgrace itself only needs the JDK. The Spring test in the README also needs these in test scope; Spring Boot manages the versions.

| | Spring Boot 4 | Spring Boot 3 |
|---|---|---|
| Spring | `org.springframework.boot:spring-boot-starter-test`, `org.springframework.boot:spring-boot-testcontainers` | the same |
| Testcontainers | `org.testcontainers:testcontainers-junit-jupiter`, `org.testcontainers:testcontainers-postgresql` | `org.testcontainers:junit-jupiter`, `org.testcontainers:postgresql` |
| Import | `org.testcontainers.postgresql.PostgreSQLContainer` | `org.testcontainers.containers.PostgreSQLContainer` |

## Common problems

Since 0.2.1, pgrace prints a hint for the first five of these when it can see a likely cause.

| What you see | Likely reason |
|---|---|
| `Pool capacity check failed: got 19 of 20 connections` | Something already holds one connection, often `@Transactional` on the test. Remove it, and check the pool size. |
| `Pool capacity check failed: got 10 of 20 connections` | The pool is smaller than the number of workers. Hikari's default is 10. Set `spring.datasource.hikari.maximum-pool-size`, or use fewer workers. |
| `Trial 1 timed out` | The test may hold a lock that the reset or the workers wait for. Again, check for `@Transactional` on the test. |
| `ERROR` with your own "sold out" exception | Declare it with `rejectsWith(...)`. If a framework wraps it, unwrap that one exception in the operation and rethrow everything else. Declaring a general wrapper can hide other failures. |
| Violated from trial 2 on, with 0 successful | With more than one trial, `reset` must restore the data before each one. |
| `ERROR` with `duplicate key value violates unique constraint` | If some calls succeeded, this can be a real finding: the database stopped a duplicate, but your code passed on the raw database error instead of its normal "already exists" answer. Handle it in your code and declare that normal exception. Declaring the database exception would hide the problem. If no call succeeded, check that `reset` removes the old rows. |
| Passes, but you expected a bug | Add `checkPoolCapacity()`, and read [what pgrace can miss](#what-pgrace-can-miss). |

## Check the saved rows too

Counting successes is often enough. An `invariant` also checks the committed data with SQL. See [`ReservationRaceTest.java`](../pgrace-spring-example/src/test/java/io/github/mostavassoli/pgrace/springexample/ReservationRaceTest.java) for the full Spring Boot + JPA test.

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

The [demo](../README.md#see-it-yourself) prints what happened and fails if any trial has an error. It does not require a violation.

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

## Two different actions

Since 0.3.0, you can race different operations. Each one gets its own worker:

```java
PgRace.on(dataSource)
    .reset("UPDATE orders SET status = 'OPEN' WHERE id = 1; DELETE FROM payment")
    .race(() -> orders.pay(1), () -> orders.cancel(1))
    .rejectsWith(OrderClosedException.class)
    .expectSuccesses(1)
    .invariant("a cancelled order has no payment",
        "SELECT status <> 'CANCELLED' OR NOT EXISTS (SELECT 1 FROM payment WHERE order_id = 1) FROM orders WHERE id = 1")
    .spreadStarts(Duration.ofMillis(100))
    .trials(200)
    .run()
    .assertNoViolations();
```

### Different start times

If "pay" does more work before it reads the order than "cancel", they may never overlap when they start together. `spreadStarts(maxDelay)` starts
one of them later in every second trial, by up to `maxDelay`. The other trials still start both together.

- **Choose the delay:** about as long as the slower operation takes. If it is too short, the race can still be missed. If it is far too long, most
  delayed trials just run one after the other.
- **Use many trials:** 200 or more. In [our tests](results.md#different-start-times), a common start showed nothing. With different start times, 10 to
  13 of 200 trials showed the bug on a slow server, but only 4 of 200 in a small, fast app, the first one at trial 100. The faster your code, the
  more trials you need.
- **It is not always better.** A race that shows up with a common start shows up less often, because only half of the trials start together.
- It needs exactly two workers, and also works with `race(2, operation)`.

If a trial fails, the report shows its planned delay. The delays are the same in every run, but the exact timing is not.

## Write a rule that catches the bug

pgrace only sees what you check. These mistakes let a real bug pass:

- **Only checking the final number.** When the last item is sold ten times, the stock can still be 0. Also count the orders, or use
  `expectSuccesses(1)`.
- **Only checking the current state.** If you keep a history, check that it adds up too. Two changes can leave the right stock and a wrong history.
- **Not testing the rule itself.** Run the operations one after the other first. The rule must pass, and the second call must be refused.
  Then, if you can, remove the lock or the condition that protects the data. The test should fail.

## Plain JDBC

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

`PgRace` and `RaceReport` are in `io.github.mostavassoli.pgrace`. The library only needs the JDK. `assertNoViolations()` throws `AssertionError`, so it works with any test framework. The library runs on Java 17 or newer. To build and test it together with the examples, run `mvn verify` with Java 21 and Docker.

## How a trial runs

- Use a disposable database. If you supply reset SQL, it is committed on a separate connection before each trial. Multiple statements are allowed. Leave transaction control to pgrace.
- Every worker reaches the start gate before release. Borrow connections inside the operation, after release. Use a pool with at least as many connections as workers; a smaller pool can serialize the race. Add `checkPoolCapacity()` to abort the run in that case.
- Each operation owns its transaction and returns or throws only after commit or rollback. In Spring, do not put `@Transactional` on the test class or method. The transaction is bound to the test thread, not the workers, and uncommitted setup may be invisible to them.
- An operation either succeeds, throws a declared business rejection, hits a database conflict (`40P01` or `40001` anywhere in its cause chain), or errors. Conflicts take precedence. `rejectsWith` matches only the top-level exception, not its causes. Spring and other frameworks may wrap your exception; unwrap it in the operation, or declare the wrapper if it is specific enough.
- After all workers finish, each invariant runs on a fresh connection. Use a read-only query that returns one row with one non-null SQL boolean. `false` or a success-count mismatch is a violation unless the trial also had an error. Unexpected operation exceptions, SQL errors, and malformed results are errors. The report counts violated trials and error trials separately. `assertNoViolations()` fails on either.
- The default is one trial with a 30-second timeout. Set `trialTimeout(Duration)` to change it. An abort throws `RaceAbortedError`, an `AssertionError` with the completed trials in `partialReport()`. On timeout, pgrace requests interruption but cannot force operations to stop. It never starts another trial after a timeout; do not reuse that test data until the operations have stopped.

The start gate improves the chance of overlap. It cannot guarantee that SQL overlaps or that a bug shows up. A pass means no violation was seen, not that none can happen.

### What pgrace can miss

pgrace lines up when operations start, not when they reach the risky query. It works best when all workers run the same operation. If one operation does more work before its check than the other, one can finish before the other reads, in every trial. For example, a "pay" that runs several lookups first may never overlap with a quick "cancel", so a real bug between them passes. More trials alone do not fix this. Try [different start times](#different-start-times). They helped in our tests, but with a very slow operation
or a wrong delay the race can still be missed. For a certain overlap, make both operations wait for each other after the read with your own barrier, as in `forcedRaceIsAlwaysReported` in [`ShopTest.java`](../pgrace-example/src/test/java/io/github/mostavassoli/pgrace/example/ShopTest.java).

## Stricter checks

Added in 0.2.0. See the [changelog](../CHANGELOG.md) before upgrading from 0.1.0.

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

The reasons, rejected ideas and review findings are in [`openspec/`](../openspec/README.md).
