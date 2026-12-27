# Tasks

## 1. Java 17

- [ ] 1.1 Replace the Java 21 calls in the library and its tests, and set `--release 17` in `pgrace/pom.xml`
- [ ] 1.2 CI: `mvn -B -ntp -pl pgrace verify` on Java 17, next to the full build on Java 21
- [ ] 1.3 Run the README test in a Spring Boot 3.5 app on Java 17

## 2. Hints

- [ ] 2.1 Spring transaction, with a test in the Spring example that opens a transaction on the test thread
- [ ] 2.2 Small pool, undeclared exception and missing `reset`: for each, one test where the hint appears and one where it must not
- [ ] 2.3 Verify that reports without a hint are unchanged

## 3. Finish

- [ ] 3.1 Repeat the beginner mistakes from the first-use test and compare the output with version 0.2.0
- [ ] 3.2 Update README (Java 17), guide and changelog
- [ ] 3.3 `mvn verify` on Windows and Linux CI, then an independent review of the code
- [ ] 3.4 Open the pull request, set `x-pr`, archive, and let Mostafa merge
- [ ] 3.5 Release 0.2.1 in a separate change; Mostafa signs and publishes
