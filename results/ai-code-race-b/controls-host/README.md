# Arm B freeze: host wiring checks

These are the existing handwritten controls, not Arm B samples. The checks
used a fresh temporary copy of the standalone Maven project with no sample
directories. The runner wrote its usual control paths in that copy, and the
evidence was copied here. Arm A evidence was not changed.

The [unit-test log](unit-tests.log) covers `SampleSlotTest` (both arms share
the offline/review guard and use distinct evidence paths) and
`MissingItemFailureTest` (the approved Arm A smoke amendment).
All five unit tests and the [root `mvn verify`](root-verify.log) passed.

| Host control | Violated trials | Successes | Declared rejections | DB conflicts | Errors |
| --- | ---: | ---: | ---: | ---: | ---: |
| [Unsafe](unsafe/raw.log) | 100/100 | 1,994 | 6 | 0 | 0 |
| [Atomic](atomic/raw.log) | 0/100 | 100 | 1,900 | 0 | 0 |

Both passed all three sequential smoke cases. The unsafe control oversold
in all 100 trials, and the atomic control had no observed violation.

The host runs do not replace the two online controls required by
[the Arm B plan](../PLAN.md) in the new VM before sample transfer.
