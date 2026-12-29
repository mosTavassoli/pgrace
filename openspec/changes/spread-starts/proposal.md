# Proposal

Written before the code and approved by Mostafa on December 29.

## Why

All workers start together. If one operation does more work before its risky read than the other, the race may never appear, in any number of
trials. This is the main known limit of pgrace.

An experiment on December 29 showed that different start times help. A real Apache Fineract server has a known race between two approvals (found
and fixed by its own developers, not yet merged). One caller sent some GET requests before its approval. Violated trials of 200:

| GET requests first | Common start | Spread start times, 3 rounds |
|---|---|---|
| 0 | 200 | 130, 128, 140 |
| 1 | 171 | 118, 127, 121 |
| 3 | 0 | 23, 28, 24 |
| 10 | 0 | 17, 20, 19 |

With the fix, 0 of 200 trials were violated (0 and 3 requests). In that experiment, pgrace measured the range itself. This change lets the user set
it, so the experiment must be repeated with the final code.

## What Changes

- Add `spreadStarts(Duration maxDelay)`: every second trial starts one of the two workers later, by up to `maxDelay`.
- The report says which start times were used.

Without the new method, nothing changes.

## Capabilities

### New Capabilities

- `race-start-times`: when the workers of a trial start.

### Modified Capabilities

- `race-reports`: reports say which start times were used.

## Not in this change

- Measuring a good delay automatically.
- More than two workers.
- `meetAfterQuery`.

## Impact

- Library: `PgRace`, `RaceReport`. No change to public records.
- Release: 0.3.0, as a separate pull request, together with the guide.
