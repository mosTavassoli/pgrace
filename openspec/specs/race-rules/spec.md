# race-rules Specification

## Purpose

The rules that decide whether a completed trial is violated: expected outcome counts and invariants on committed data.

## Requirements

### Requirement: Expected outcome counts
The library SHALL let users set an exact number of rejections, an exact number of database conflicts, and a minimum number of successes per trial. An error-free trial that misses one of them SHALL be violated.

#### Scenario: Conflicts instead of rejections
- **GIVEN** 1 success, 2 rejections and 0 conflicts are expected
- **WHEN** 1 operation succeeds and 2 hit a serialization failure
- **THEN** the trial is violated

#### Scenario: More successes than the minimum
- **GIVEN** at least 2 successes are expected
- **WHEN** 3 operations succeed
- **THEN** the trial is not violated by that rule

### Requirement: Expected counts are skipped after an operation error
The library SHALL NOT evaluate the expected rejections, conflicts or minimum successes in a trial where an operation errored, because its counts are incomplete.

#### Scenario: An operation errors
- **WHEN** an operation throws an undeclared exception
- **THEN** the trial is an error and those counts are not listed as failed

### Requirement: Invariants are read-only
The library SHALL run each invariant in a read-only transaction and roll it back. This guards against mistakes. It is not a sandbox: SQL that contains its own transaction control can still write.

#### Scenario: An invariant writes
- **GIVEN** stock is 7
- **WHEN** an invariant updates stock to 0 and returns true
- **THEN** the invariant is an error
- **AND** stock is still 7

#### Scenario: An invariant contains several statements
- **WHEN** an invariant is `SELECT true; COMMIT`
- **THEN** the invariant is an error, not a pass

### Requirement: Invariant cleanup keeps the original failure
The library SHALL roll back and return the connection after every invariant. If the query and the cleanup both fail, it SHALL report the query failure first and include the cleanup failure.

#### Scenario: Query and rollback both fail
- **WHEN** the invariant query fails and the rollback fails too
- **THEN** the report shows the query failure followed by the rollback failure
