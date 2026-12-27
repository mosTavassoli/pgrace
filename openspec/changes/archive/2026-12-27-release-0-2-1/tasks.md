# Tasks

- [x] 1.1 Set the version to 0.2.1 in all four POMs and finish the changelog; verified by `mvn verify`
- [x] 1.2 Build the release artifacts without signing; the library, sources and Javadoc JARs were created
- [x] 1.3 Compare the public API with the published 0.2.0 JAR using `javap`; it is the same

## Workflow follow-up

- The owner signs, uploads and publishes 0.2.1, following `RELEASING.md`.
- After it is on Maven Central: create the `v0.2.1` tag and GitHub release, and test it in a new app on Java 17.
- In a second pull request with its own change: update README and guide, and set the next development version.
