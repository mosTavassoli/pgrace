# Proposal

Written before the work.

## Why

pgrace 0.1.0 can report a pass when a small connection pool prevented any race. The fix is on `master` but not on Maven
Central, so people who install pgrace today do not get it.

## What Changes

Before publishing, in one pull request:

- Set the version to 0.2.0 in the root, library and both example POMs. It is a minor version, not a patch, because
  invariants that write or lock rows now fail and report text changed.
- Make `RELEASING.md` work for any version instead of naming 0.1.0.
- Write the release notes, with the behavior change first.

After 0.2.0 is visible on Maven Central, in a second pull request:

- Change the README install version to 0.2.0, turn "Unreleased changes" into normal documentation, and add
  `checkPoolCapacity()` to the quickstart.
- Set the next development version, 0.2.1-SNAPSHOT.

The README is not changed first, because its install instructions would point to a version that does not exist yet.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

None. The behavior was specified in `2026-12-23-stop-silent-passes`.

## Impact

- No library code changes.
- The owner signs, uploads and clicks **Publish**. A Maven Central release cannot be changed or deleted.
- The `v0.2.0` tag and GitHub release are created only after publishing.
- Out of scope: worker indexes, SQLSTATE matching and wider CI. They can follow in 0.3.0.
