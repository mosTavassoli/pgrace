# Tasks

## 1. After the release

- [x] 1.1 Confirm that 0.2.0 on Maven Central matches the signed upload; the JAR hashes are equal and the signature is valid
- [x] 1.2 Tag the release commit and create the GitHub release; the published sources match the tag

## 2. Documentation

- [x] 2.1 Update the README and the Spring example; verified by `mvn verify`
- [x] 2.2 Update `RELEASING.md` with the `gpg` steps used for 0.2.0
- [x] 2.3 Set 0.2.1-SNAPSHOT in all four POMs; verified by `mvn verify`
