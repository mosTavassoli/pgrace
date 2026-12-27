# Proposal

## Why

0.2.1 is on Maven Central, but the README still installs 0.2.0 and says that pgrace needs Java 21.

## What Changes

- Install 0.2.1 in the README, say Java 17, and mention the hints in README and guide.
- Record in `RELEASING.md` why an upload can fail with 403: the first try for 0.2.1 ran before the merged version was pulled.
- Set the development version to 0.2.2-SNAPSHOT.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

None. Documentation and versions only.

## Impact

No library code changes.
