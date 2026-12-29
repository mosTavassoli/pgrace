# Proposal

Mostafa approved the idea on December 29, after seeing a first version of the code.

## Why

`race(n, op)` runs one operation on every worker. Many real races are between two different operations, such as "pay" and "cancel". Users can
already do that, but they have to write their own counter that gives each worker its operation. We needed that code twice in one day, for tests
of Apache Fineract and of a small online shop.

## What Changes

- Add `race(op1, op2, ...)`: one worker for each operation.

`race(n, op)` does not change. The report and the rules that decide whether a run passes do not change.

## Capabilities

### New Capabilities

- `race-operations`: which operations the workers of a trial run.

### Modified Capabilities

None.

## Not in this change

- Names for operations, or showing which operation succeeded.
- Different start times. pgrace can still miss a race if one operation reaches its check much later than the other. That is planned as its own
  change.

## Impact

- Library: `PgRace`, one new public method.
- Release: 0.3.0, as a separate pull request, together with the guide.
