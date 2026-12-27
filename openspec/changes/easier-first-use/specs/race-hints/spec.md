# Spec Delta

## Purpose

Short hints that help a user find a likely setup mistake, without changing the result of a run.

## ADDED Requirements

### Requirement: Hint about an open Spring transaction
If a run is started inside a Spring transaction on the calling thread and it aborts or has an error, the message SHALL say so and advise removing `@Transactional` from the test. Without Spring, the library SHALL work as before.

#### Scenario: Transaction holds a connection
- **GIVEN** a test with `@Transactional`, a pool of 20 and 20 workers
- **WHEN** a run with the pool check aborts
- **THEN** the message names the Spring transaction and does not advise a larger pool

#### Scenario: Spring is not present
- **WHEN** a run aborts in a project without Spring
- **THEN** the message does not mention a transaction and no other error occurs

### Requirement: Hint about too few connections
If the pool check gets fewer connections than workers and no Spring transaction is open, the message SHALL advise a larger pool or fewer workers.

#### Scenario: Default pool
- **WHEN** a pool of 10 is checked for 20 workers
- **THEN** the message names `spring.datasource.hikari.maximum-pool-size`

### Requirement: Hint about an undeclared exception
If the first failing trial has an operation error that is an exception without a database error in its causes, the report SHALL show how to declare it with `rejectsWith`, in case it is an expected refusal.

#### Scenario: Forgotten rejection
- **WHEN** an operation throws an undeclared `SoldOutException`
- **THEN** the trial is still an error and the report shows `.rejectsWith(SoldOutException.class)`

#### Scenario: Database error
- **WHEN** the operation error was caused by an `SQLException`
- **THEN** the report has no such hint

### Requirement: Hint about a missing reset
If no reset is set and the first failing trial is not the first trial, the report SHALL say that shared data must be restored before each trial.

#### Scenario: Stock is used up
- **GIVEN** stock is 1 and no reset is set
- **WHEN** trial 1 passes and trial 2 has no success
- **THEN** the report is still `VIOLATED` and mentions `reset`

### Requirement: Warning for a pass without a pool check
When `assertNoViolations()` passes and the pool was not checked, the library SHALL log one warning that names `checkPoolCapacity()`.

#### Scenario: Pool was checked
- **WHEN** a run with the pool check passes
- **THEN** no warning is logged
