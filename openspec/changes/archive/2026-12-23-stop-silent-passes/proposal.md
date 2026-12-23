# Proposal

Written after the code, from the review record and test results. Pull request: https://github.com/mosTavassoli/pgrace/pull/3

## Why

pgrace could report "No violation seen" when no race had been possible. On PostgreSQL 17.9, a naive read-check-write
bug was caught in 49 of 50 trials with a pool of 20 connections, and passed 50 of 50 with a pool of 1. The report did
not mention the pool. An article about pgrace was published the same day, so new users could hit this.

Two related problems turned up in review: an invariant could change the data it was checking and pass, and one success
with 19 serialization failures satisfied `expectSuccesses(1)`.

## What Changes

- Add an opt-in check that the pool can give every worker its own PostgreSQL session at once.
- Add expected counts for rejections, database conflicts and minimum successes. Reject impossible combinations.
- **BREAKING**: run invariants in a read-only transaction that is rolled back. Invariants that write or lock rows,
  such as `SELECT ... FOR UPDATE`, are now errors.
- Show totals, trials without a success, and the pool check status in passing reports.
- Start error-only reports with `ERROR` instead of `VIOLATED in 0`.
- Treat missing outcome counts in a trial result as zero instead of throwing a `NullPointerException`.

## Capabilities

### New Capabilities

- `race-preconditions`: checks made before the first trial, so a run that cannot race is not reported as a pass.
- `race-rules`: expected outcome counts and invariants that decide whether a trial is violated.
- `race-reports`: what a report says about passes, violations and errors.

### Modified Capabilities

None. These are the first specs in this repository.

## Impact

- Library: `PgRace`, `RaceReport` and the new internal class `PoolCheck`. No new runtime dependency.
- API: four new builder methods. Existing public methods and record components are unchanged.
- Report text changed, which matters if anything parses it.
- Not in 0.1.0. The README lists it as unreleased.
