# race-hints Specification

## Purpose

Short hints that help a user find a likely setup mistake, without changing the result of a run.

## Requirements

### Requirement: Hints do not change the result
A hint SHALL be added after the original message or report and SHALL NOT change whether a run passes, is violated, has an error or aborts.

#### Scenario: No sign of a mistake
- **WHEN** a violated run has a reset, no operation error and no open Spring transaction
- **THEN** its report has no hint

### Requirement: Hint about an open Spring transaction
If a Spring transaction is open on the thread that starts the run, and the pool check fails, a trial times out or an operation has an error, the message SHALL say so and advise checking `@Transactional` on the test. Without Spring, the library SHALL work as before.

#### Scenario: Transaction holds a connection
- **GIVEN** a test with `@Transactional`, a pool of 20 and 20 workers
- **WHEN** the pool check aborts the run
- **THEN** the message names the open Spring transaction before any advice about the pool size

#### Scenario: Spring is not present
- **WHEN** a run aborts in a project without Spring
- **THEN** the message does not mention a transaction and no other error occurs

### Requirement: Hint about a small pool
If the pool check got at least one connection but fewer than the workers because borrowing timed out, the message SHALL advise a larger pool or fewer workers.

#### Scenario: Default pool
- **WHEN** a pool of 10 is checked for 20 workers
- **THEN** the message names `spring.datasource.hikari.maximum-pool-size`

#### Scenario: A query hangs
- **WHEN** the check has its second connection and the query on it does not return in time
- **THEN** the message has no advice about the pool size

#### Scenario: Shared session
- **WHEN** the check fails because two connections share one session
- **THEN** the message has no advice about the pool size

### Requirement: Hint about an undeclared exception
If the first operation error of the first failing trial is an exception without an `SQLException` in its causes, the report SHALL mention `rejectsWith` in case it is an expected business refusal.

#### Scenario: Forgotten rejection
- **WHEN** an operation throws an undeclared "sold out" exception
- **THEN** the trial is still an error and the report mentions `rejectsWith`

#### Scenario: Database error
- **WHEN** the operation error was caused by an `SQLException`
- **THEN** the report does not mention `rejectsWith`

### Requirement: Hint about a missing reset
If no reset is set and the first failing trial is violated and is not the first trial, the report SHALL say that shared data must be restored before each trial.

#### Scenario: Stock is used up
- **GIVEN** stock is 1 and no reset is set
- **WHEN** trial 1 passes and trial 2 has no success
- **THEN** the report is still `VIOLATED` and mentions `reset`
