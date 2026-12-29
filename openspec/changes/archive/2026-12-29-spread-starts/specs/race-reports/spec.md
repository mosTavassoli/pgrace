# Spec Delta

## ADDED Requirements

### Requirement: Reports show the start times
If start times were spread, every report with completed trials SHALL say how many trials started together, how many had a delayed start and the longest delay. If a trial failed, the report SHALL give the planned delay of the first failing trial. Without spread start times, the text SHALL NOT mention them.

#### Scenario: Pass
- **WHEN** 4 trials with a longest delay of 100 ms pass
- **THEN** the report says that 2 started together and 2 started up to 100 ms apart

#### Scenario: Violation in a delayed trial
- **WHEN** trial 2 is the first failing trial
- **THEN** the report says how much later the second worker was planned to start
