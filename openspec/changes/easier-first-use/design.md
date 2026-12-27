# Design

## Goals / Non-Goals

**Goals:** a new user finds the cause of a setup mistake from pgrace's own output, and Java 17 projects can use pgrace.

**Non-Goals:** new options, or changing the verdict of any run.

## Decisions

### Detect the Spring transaction instead of guessing
`run()` asks Spring's `TransactionSynchronizationManager.isActualTransactionActive()` on the calling thread, by reflection. Without Spring on
the classpath, or if the call fails, there is no hint and no error. So the hint appears only when a transaction is really open, and pgrace
gets no Spring dependency.

It is a hint on an errored or aborted run, not a new failure. With committed data and a large enough pool, such a test can work today, and a
patch release should not break it.

### Hints only when something can be seen

| Situation | Hint |
|---|---|
| Errored or aborted run, Spring transaction open on the calling thread | `run() was called inside a Spring transaction. Remove @Transactional from the test.` |
| Pool check got fewer connections than workers | `Use a larger pool (Spring Boot: spring.datasource.hikari.maximum-pool-size) or fewer workers.` |
| First operation error is an exception, not an `Error`, with no `SQLException` in its causes | `If this is an expected refusal, declare it: .rejectsWith(SoldOutException.class)` |
| First failing trial is not trial 1, and no `reset` is set | `No reset is set. If the trials share data, restore it with reset(...).` |

The Spring hint replaces the pool hint, because a larger pool would only hide the mistake. The wording stays "if" where pgrace cannot be sure.

### One warning for a pass without a pool check
`assertNoViolations()` logs one warning through `System.Logger`, which is part of the JDK: the run passed, but the pool was not checked; add
`checkPoolCapacity()`.

Rejected:

- **Check by default:** it can abort runs that work today, for example 20 workers on a pool of 10.
- **Print to standard output:** cannot be turned off.
- **Read Hikari's pool size by reflection:** covers one pool only, and `checkPoolCapacity()` already answers the question for all of them.

### Java 17
The library is compiled with `--release 17`. A trial compile showed five places that need Java 21: four thread builders and `List.reversed()`.
`Thread.join(Duration)` also needs replacing. Tests and examples may stay on Java 21, but CI must also run the library's tests on a Java 17
runtime, because compiling alone does not prove that it runs.

## Risks / Trade-offs

- [A hint points to the wrong cause] -> It never replaces the original message, and is one line at the end.
- [Spring renames the class] -> The hint disappears. Nothing else changes. A test in the Spring example notices it.
- [The warning annoys users who do not want the check] -> It can be turned off through the logger name `io.github.mostavassoli.pgrace`.

## What reviews found

To be filled in.
