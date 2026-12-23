# Tasks

Recorded after the work was done.

## 1. Reproduce

- [x] 1.1 Reproduce the false pass on PostgreSQL 17.9: 49 of 50 trials violated with a pool of 20, 0 of 50 with a pool of 1
- [x] 1.2 Reproduce an invariant changing stock from 7 to 0 and passing

## 2. Pool capacity check

- [x] 2.1 Add the opt-in check; verified by `ShopTest.poolCheckCatchesAPoolThatHidesTheNaiveRace`
- [x] 2.2 Compare PostgreSQL sessions; verified by the two `poolCheckIsNotFooledBy...` tests in `ReservationRaceTest`
- [x] 2.3 Return connections after failure or interruption, within a bounded wait; verified by the `poolCheck...` tests in `PgRaceTest`

## 3. Rules

- [x] 3.1 Add expected rejections, conflicts and minimum successes; verified by `PgRaceTest`
- [x] 3.2 Reject impossible combinations; verified by `PgRaceTest.validatesExpectedOutcomes`
- [x] 3.3 Run invariants read-only and always clean up; verified by `ShopTest.invariantCannotChangeTheData` and `PgRaceTest`

## 4. Reports

- [x] 4.1 Show totals, trials without a success and pool status on a pass, and lead with `ERROR` when there are only errors; verified by `PgRaceTest`
- [x] 4.2 Treat missing outcome counts as zero; verified by `PgRaceTest.missingOutcomesCountAsZero`

## 5. Integration checks

- [x] 5.1 Add a forced interleaving that must be reported in every trial; verified by `ShopTest.forcedRaceIsAlwaysReported`
- [x] 5.2 Remove seven fixes one at a time in a scratch copy and confirm that a test fails each time
- [x] 5.3 Repeat the library unit tests 15 times without a failure
- [x] 5.4 Run `mvn verify` on Windows and on Linux CI: 52 tests passed and 1 opt-in demo skipped on both
- [x] 5.5 List the changes in the README as unreleased
