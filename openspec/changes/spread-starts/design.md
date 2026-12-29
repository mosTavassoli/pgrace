# Design

## Goals / Non-Goals

**Goals:** find races that a common start misses, without any change to the code under test.

**Non-Goals:** a guarantee, or a replacement for the common start.

## Decisions

### The user sets the longest delay
The first plan ran each operation alone and used its duration. GPT-6.3 Astra advised against it before any code was written, and we agreed: the
first calls are often slow, an operation can fail, hang or have effects outside the database when it runs alone, and the total duration says
little about when the risky read happens. The guide will recommend a delay of about the duration of the slower operation.

### Every second trial starts together
Different start times find fewer of the races that a common start already finds (128 to 140 instead of 200 of 200). So odd trials, including the
first, keep the common start. Half and half is a compromise, not a measured optimum.

### A fixed schedule instead of random delays
The delays follow the golden ratio sequence over the range from `-maxDelay` to `+maxDelay`. It covers the range evenly for any number of trials,
and trial 4 has the same planned delay in every run. A positive delay is for the second worker, a negative one for the first.
That repeats the planned delays, not the exact timing of the threads or the SQL.

### Exactly two workers
With more workers it is unclear who should wait for whom. `race(2, op)` is allowed, because `race(op, op)` is the same thing.

### The report shows the planned delay only
A report gives the number of trials with each kind of start and the planned delay of the first failing trial. Astra also advised recording the
actual gap of every trial. Not taken over: it needs a change to the public `TrialResult` record, and the planned delay is enough to understand a
failure. Also not taken over: requiring a `reset`. Operations no longer run alone, and there is already a hint for a missing `reset`.

## Risks / Trade-offs

- [The delay is too short for the slower operation] -> The race is still missed. The report shows the longest delay, and a pass is still "not
  proof".
- [The delay is much too long] -> Most delayed trials run one after another. The other half still start together.
- [Trials take longer] -> By at most the planned delay in every second trial.
