# Proposal

## Why

0.3.0 is on Maven Central, but the README still installs 0.2.1, and nothing explains how to use the two new methods.

## What Changes

- README: install 0.3.0 and show a race between two different actions.
- Guide: how to choose the delay for `spreadStarts` and how many trials to use, and a new part about writing rules that catch the bug.
- Results: the Fineract measurements and a small new project, with their limits.
- `RELEASING.md`: check that the pull request is merged before pulling. The first upload for 0.3.0 ran before the merge and was refused, like the
  one for 0.2.1.
- Set the development version to 0.3.1-SNAPSHOT.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

None. Documentation and versions only.

## Impact

No library code changes.
