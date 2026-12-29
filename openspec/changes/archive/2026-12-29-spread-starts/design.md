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
Different start times find fewer of the races that a common start already finds (128 to 140 instead of 200 of 200 in the first experiment, which
measured the range). So odd trials, including the
first, keep the common start. Half and half is a compromise, not a measured optimum.

### A fixed schedule instead of random delays
The delays follow the golden ratio sequence over the range from `-maxDelay` to `+maxDelay`. Over many trials it approaches even coverage, and
trial 4 has the same planned delay in every run. A positive delay is for the second worker, a negative one for the first.
That repeats the planned delays, not the exact timing of the threads or the SQL. Real waits can be longer, and Java 17 rounds them to
milliseconds, so the longest delay must be at least 1 ms.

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
- [Trials take longer] -> Every second trial waits for its planned delay, and different timing can also change how long the operations take.

## Result with the final code

Same Fineract server (commit 9acebab, PostgreSQL 18.3) on one Windows machine with Docker, on December 29. One caller sends some GET requests
before its approval. Violated trials of 200:

| GET requests first | Common start | `spreadStarts(100 ms)`, 3 rounds | First hit at trial |
|---|---|---|---|
| 0 | 200 | 112, 113, 112 | 1, 1, 1 |
| 1 | 177 | 110, 110, 105 | 1, 1, 1 |
| 3 | 0 | 12, 13, 11 | 2, 2, 2 |
| 10 | 0 | 13, 12, 10 | 16, 6, 6 |

- With a longest delay of 30 ms and 10 requests, 0 of 200 were violated.
- With the fix from Fineract's pull request 7566, 0 of 200 were violated, with 0 and with 3 requests, with and without `spreadStarts`.
- The extra GET requests were added for this test. We chose 100 ms after seeing the first experiment, where the slowest caller needed 108 ms.
  A user who does not know the duration may choose a worse value.

## What the code review found

GPT-6.3 Astra reviewed the code on December 29: "merge after fixes".

- A worker could still start its operation between the end of a trial and the interrupt. It now checks for that after its delay.
- A longest delay of a few nanoseconds planned no delay but was counted as one. The minimum is now 1 ms, and the report says "planned".
- Two tests depended on real sleeping and could fail on a slow machine. They now replace the wait and check it exactly.
- This record promised too much about even coverage and extra time. Corrected.

The Fineract runs used the code before these fixes. They do not change the planned delays.
