# race-reports Specification

## Purpose

What a race report says, so that a pass shows its evidence and its limits, and errors are not mistaken for violations.

## Requirements

### Requirement: Passing reports show their evidence
A report without violations or errors SHALL show total successes, rejections and database conflicts. It SHALL show the number of trials where nothing succeeded if there were any, and whether pool capacity was checked.

#### Scenario: Pool not checked
- **WHEN** a run passes without the pool check
- **THEN** the report says that pool capacity was not checked and that a small pool can hide a race

#### Scenario: Nothing succeeded
- **WHEN** a run passes and no operation succeeded in 3 trials
- **THEN** the report says that no operation succeeded in 3 trials

### Requirement: Errors are not reported as violations
A report with errors and no violations SHALL start with `ERROR`. A report with violations SHALL start with `VIOLATED` and also give the number of error trials.

#### Scenario: Only errors
- **WHEN** the only trial has an operation error
- **THEN** the report starts with "ERROR in 1 of 1 trials. Violated trials: 0."

### Requirement: Failed checks in error trials stay visible
If a trial is an error and also failed an invariant or expected count, the report SHALL count it in a separate line.

#### Scenario: One invariant fails and another errors
- **WHEN** a trial has one false invariant and one malformed invariant
- **THEN** the report counts one error trial that also failed a check

### Requirement: Missing outcome counts are zero
A trial result created without a count for some outcome SHALL treat that count as zero.

#### Scenario: Empty counts
- **WHEN** a trial result is created with no counts and its status is read
- **THEN** no exception is thrown and every count is zero

### Requirement: Reports show the start times
If start times were spread, every report with completed trials SHALL say how many trials started together, how many had a delayed start and the longest delay. If a trial failed, the report SHALL give the planned delay of the first failing trial. Without spread start times, the text SHALL NOT mention them.

#### Scenario: Pass
- **WHEN** 4 trials with a longest delay of 100 ms pass
- **THEN** the report says that 2 started together and 2 started up to 100 ms apart

#### Scenario: Violation in a delayed trial
- **WHEN** trial 2 is the first failing trial
- **THEN** the report says how much later the second worker was planned to start
