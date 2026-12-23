# Proposal

## Why

0.2.0 is on Maven Central, but the README still installs 0.1.0. It also does not explain a blind spot found after the
release: pgrace lines up operation starts, not the risky queries.

In a local experiment on PostgreSQL 17.9 with 2 workers and 200 trials, a "pay" and "cancel" bug was caught in 200 trials
when both paths were equally long, in 147 to 160 when pay ran 3 lookups first, and in 0 when it ran 10. Random delays
between statements and random start times did not reliably fix it. The experiment code is not in the repository, so the
README describes the problem without these numbers.

## What Changes

- Install 0.2.0 in the README, and use `checkPoolCapacity()` in the examples.
- Add "What pgrace can miss" to the README, with a workaround.
- Record in `RELEASING.md` how to avoid and recover from a hanging `gpg`.
- Set the development version to 0.2.1-SNAPSHOT.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

None. Documentation, one example test and versions only.

## Impact

No library code changes.
