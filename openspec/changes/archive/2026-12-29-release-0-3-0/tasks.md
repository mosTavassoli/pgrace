# Tasks

- [x] 1.1 Set the version to 0.3.0 in all four POMs and finish the changelog; verified by `mvn verify`
- [x] 1.2 Build the release artifacts without signing; the library, sources and Javadoc JARs were created
- [x] 1.3 Compare the public API with the published 0.2.1 JAR using `javap`; only the two new methods were added

## Workflow follow-up

- The owner signs, uploads and publishes 0.3.0, following `RELEASING.md`.
- After it is on Maven Central: create the `v0.3.0` tag and GitHub release, and test it in a new app.
- In a second pull request with its own change: update README, guide and results, and set the next development version.
