# race-start-times Specification

## Purpose

When the workers of a trial start, so that a race can be found even if one operation is slower than the other.

## Requirements

### Requirement: Common start by default
Unless different start times are requested, the library SHALL release all workers together in every trial.

#### Scenario: Not requested
- **WHEN** a race runs without `spreadStarts`
- **THEN** no worker is delayed

### Requirement: Spread start times
When requested, the library SHALL release the workers together in odd trials. In even trials it SHALL delay one of the two workers by up to the given time, sometimes the first and sometimes the second. The planned delays SHALL be the same in every run with the same setting.

#### Scenario: First trials
- **GIVEN** a longest delay of 100 ms
- **WHEN** 4 trials run
- **THEN** trials 1 and 3 start together, trial 2 delays the second worker and trial 4 delays the first worker

#### Scenario: Interrupted during a delay
- **WHEN** a trial is aborted while a worker waits for its delayed start
- **THEN** that worker does not run its operation

### Requirement: Settings that cannot work are rejected
The library SHALL reject a run with spread start times before touching the database if it does not have exactly two workers, has fewer than two trials, or has a longest delay that is not shorter than the trial timeout. The longest delay SHALL be at least 1 ms.

#### Scenario: Three workers
- **WHEN** a race with three workers asks for spread start times
- **THEN** the run is rejected as wrongly configured

#### Scenario: One trial
- **WHEN** a race with one trial asks for spread start times
- **THEN** the run is rejected as wrongly configured
