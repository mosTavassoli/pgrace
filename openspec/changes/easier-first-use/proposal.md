# Proposal

Written before the code. Status: waiting for approval.

## Why

An AI session played a new developer with only the public README and version 0.2.0. pgrace found the bug in its app, but typical beginner
mistakes led to messages that did not name the cause:

- `@Transactional` on the test gave "got 19 of 20 connections", so a user would only enlarge the pool.
- An undeclared "sold out" exception was an error, without a word about `rejectsWith`.
- A missing `reset` looked like a bug from trial 2 on.
- With a pool of 1, buggy code passed. `assertNoViolations()` printed nothing about it.

pgrace also requires Java 21, although Spring Boot 3 and 4 run on Java 17. Those teams cannot use it at all.

## What Changes

- Support Java 17.
- Add a short hint to a failing or aborted run when pgrace can see a likely cause: a Spring transaction on the calling thread, an undeclared
  exception, a missing `reset`, or too few connections.
- Log one warning when `assertNoViolations()` passes without a pool check.

No new methods and no new dependency. Which runs pass or fail does not change.

## Capabilities

### New Capabilities

- `race-hints`: short hints about likely setup mistakes.

### Modified Capabilities

None. Existing report lines stay as they are.

## Not in this change

- `meetAfterQuery`, other databases, or a pool check by default.
- Naming the phase in a timeout, and showing the values behind a failed invariant.

## Impact

- Library: `PgRace`, `RaceReport`, `PoolCheck`.
- Some failing reports get an extra line at the end. Code that compares the whole text may need a change.
- Release: 0.2.1, as a separate pull request.
