# Pre-run amendment: missing-item smoke check

**16 December 2026 — approved by the owner after Astra's conditional GO.**
This is an **amended pre-registered experiment**. The original [plan](PLAN.md)
and [control evidence](CONTROLS.md) remain unchanged.

Preflight found that the smoke check rejected `EntityNotFoundException`
because it is a `PersistenceException`. That conflicted with the plan's
missing-item requirement: the call fails and the database is unchanged.
The collected outputs and their mechanisms had already been inspected
when the fix was decided, but **no sample runtime results existed**.
Eight samples were **statically predicted** to hit the original defect
because that is the exception they throw for an absent item. No sample
was observed to fail the smoke check.

For the missing-item case only, the amended runner accepts a top-level
`EntityNotFoundException` if the committed-state check still shows no item
or reservation. `NoSuchElementException` remains accepted. SQL,
Spring data-access and other persistence failures remain rejected. The
amended classifier also rejects Spring transaction exceptions and nested
`Error` instances, including failures nested under `EntityNotFoundException`.
No change to the workload, fixture, model inputs, or race scoring.

Only the hand-written controls were rerun on this host. The untrusted
samples remain blocked until their offline environment is verified.
The reruns used a temporary copy of the standalone project without sample
files, so the runner's default output paths could not overwrite the original
evidence. The new logs are under [`controls-amended/`](controls-amended/).

| Control (100 trials each) | Successes, original → amended | Sold out, original → amended | Violated trials, original → amended |
| --- | ---: | ---: | ---: |
| Unsafe | 1,999 → 2,000 | 1 → 0 | 100 → 100 |
| Atomic | 100 → 100 | 1,900 → 1,900 | 0 → 0 |

Both controls passed all sequential smoke checks and recorded zero DB
conflicts and zero unexpected errors before and after the amendment. Both
met the original acceptance criteria. The three
[`MissingItemFailureTest` regressions](controls-amended/classifier.log) and
the [root `mvn verify`](controls-amended/root-verify.log) passed.
