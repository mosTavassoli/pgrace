# Proposal

## Why

Java 17 support and the hints about setup mistakes are on `master`, but not on Maven Central.

## What Changes

- Set the version to 0.2.1 in all four POMs and finish the changelog. It is a patch version: the public API is the same as in 0.2.0, and the rules
  that decide whether a run passes did not change.

After 0.2.1 is visible on Maven Central, in a second pull request: README and guide (Java 17, version 0.2.1, the new hints), and the next
development version. The README is not changed first, because its install instructions would point to a version that does not exist yet.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

None. The behavior was specified in `2026-12-27-easier-first-use`.

## Impact

- No library code changes.
- The owner signs, uploads and clicks **Publish**. A Maven Central release cannot be changed or deleted.
- The `v0.2.1` tag and GitHub release are created only after publishing.
