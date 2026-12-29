# Proposal

## Why

Races between different operations and different start times are on `master`, but not on Maven Central.

## What Changes

- Set the version to 0.3.0 in all four POMs and finish the changelog. It is a minor version: two public methods are new, and nothing was
  removed or changed.

After 0.3.0 is visible on Maven Central, in a second pull request: README, guide and results, and the next development version. The README is not
changed first, because its install instructions would point to a version that does not exist yet.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

None. The behavior was specified in `2026-12-29-race-different-operations` and `2026-12-29-spread-starts`.

## Impact

- No library code changes.
- The owner signs, uploads and clicks **Publish**. A Maven Central release cannot be changed or deleted.
- The `v0.3.0` tag and GitHub release are created only after publishing.
