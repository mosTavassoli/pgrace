# Proposal

## Why

The README was hard for a new visitor. An AI session played a developer who only had the public README and version 0.2.0. It found a bug in
its own Spring Boot app on the first run, but it also found that the next step was unclear on the first screen, the Spring test had no
imports or container setup, and the linked example did not compile on Spring Boot 3.

## What Changes

- Shorten the README: the bug, the smallest test, the result, a demo, a complete test to copy, and the AI skill.
- Move the details to `docs/guide.md` and the measurements, case studies and full study results to `docs/results.md`.
- Add the test dependencies for Spring Boot 3 and 4 and a table of common problems.
- Keep the README heading "Tried on real projects", because other pages link to it, and keep the main limits next to the numbers.

## Rejected

- **Better error messages in the same change.** They need code and a release.
- **Only the one-trial test.** It found the bug in all 8 runs of this example, but other races are harder to hit. The test to copy uses 20 trials.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

None. Documentation only.

## Impact

No library code, API or dependency changes, and no new release.
