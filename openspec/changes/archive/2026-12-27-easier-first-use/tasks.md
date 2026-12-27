# Tasks

## 1. Java 17

- [x] 1.1 Replace the Java 21 calls in the library and its tests, and set `--release 17` in `pgrace/pom.xml`
- [x] 1.2 CI: `mvn -B -ntp -pl pgrace verify` on Java 17, next to the full build on Java 21
- [x] 1.3 Run the README test in a Spring Boot 3.5 app on Java 17

## 2. Hints

- [x] 2.1 Spring transaction, with a test in the Spring example that opens a transaction on the test thread
- [x] 2.2 Small pool, undeclared exception and missing `reset`: for each, one test where the hint appears and one where it must not
- [x] 2.3 Verify that reports without a hint are unchanged

## 3. Finish

- [x] 3.1 Repeat the beginner mistakes from the first-use test and compare the output with version 0.2.0
- [x] 3.2 Update the changelog. README and guide change with the release, because they describe the released version
- [x] 3.3 `mvn verify` on Windows and Linux CI, then an independent review of the code
- [x] 3.4 Open the pull request, set `x-pr`, archive, and let Mostafa merge
- [x] 3.5 Moved to its own change: release 0.2.1 with README (Java 17) and guide; Mostafa signs and publishes
