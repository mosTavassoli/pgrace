# Proposal

## Why

A fresh AI session, given only the public pages and version 0.2.1, wrote a first test for an open-source Spring Boot 3.4 app. The first run
gave a useful result, but two things were unclear:

- The report said `ERROR` with no violation, because a unique constraint stopped the duplicates and the app passed on the raw database error.
  The guide did not say that this can be a real finding. A reader could declare the database exception as a normal rejection and hide it.
- The README said the test is for Spring Boot 4. Spring Boot 3 was only named in a code comment and in the guide.

## What Changes

- Add this case to the table of common problems in the guide.
- Say in the README that the test is for Spring Boot 4 or 3.

## Rejected

- **A hint in the report for this case.** It needs code and a release, so it can be considered for the next one.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

None. Documentation only.

## Impact

No library code, API or dependency changes, and no new release. This was one AI session and one app that already had the test dependencies.
It does not replace feedback from a real user.
