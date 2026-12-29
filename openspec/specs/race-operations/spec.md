# race-operations Specification

## Purpose

Which operations the workers of a trial run at the same time.

## Requirements

### Requirement: Different operations in one race
The library SHALL let users race two or more different operations. In every trial, each operation SHALL run exactly once, on its own worker, and all workers SHALL be released together.

#### Scenario: Pay and cancel
- **WHEN** a race has the operations "pay" and "cancel" and runs 3 trials
- **THEN** each trial runs "pay" once and "cancel" once, at the same time

#### Scenario: Different outcomes
- **GIVEN** the second operation always throws a declared rejection
- **WHEN** the race runs
- **THEN** each trial counts one success and one rejection

### Requirement: Worker count follows the operations
With different operations, the worker count SHALL be the number of operations, for the pool check and for the limits of expected outcomes.

#### Scenario: Too many expected successes
- **WHEN** two operations are raced and 3 successes are expected
- **THEN** the run is rejected as wrongly configured

### Requirement: The last race call is used
If operations are set more than once, the library SHALL use only the last call.

#### Scenario: Both forms are used
- **WHEN** three operations are set and then one operation for 2 workers
- **THEN** a trial runs only the last operation, twice
