# Tasks

## 1. Prepare the release

- [x] 1.1 Set the version to 0.2.0 in all four POMs; verified by `mvn verify` (52 tests passed, 1 opt-in demo skipped)
- [x] 1.2 Add `CHANGELOG.md` with the behavior changes first; checked against `2026-12-23-stop-silent-passes`
- [x] 1.3 Make `RELEASING.md` work for any version; verified by reading the steps in order
- [x] 1.4 Build the release artifacts without signing; the library, sources and Javadoc JARs were created
- [x] 1.5 Compare the public API with the published 0.1.0 JAR using `javap`; four builder methods were added and nothing was removed

## Workflow follow-up

- The owner signs, uploads and publishes 0.2.0, following `RELEASING.md`.
- After it is on Maven Central: create the `v0.2.0` tag and GitHub release.
- In a second pull request with its own change: update the README and set 0.2.1-SNAPSHOT.
