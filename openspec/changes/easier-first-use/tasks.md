# Tasks

## 1. Java 17

- [ ] 1.1 Replace the Java 21 calls and compile the library with `--release 17`
- [ ] 1.2 Run the library's tests on a Java 17 runtime in CI, next to the Java 21 build
- [ ] 1.3 Run the README test in a Spring Boot 3.5 app on Java 17

## 2. Hints

- [ ] 2.1 Spring transaction, with a test in the Spring example that puts `@Transactional` on a test
- [ ] 2.2 Too few connections, undeclared exception, missing `reset`; one test for each hint and one where it must not appear
- [ ] 2.3 Verify that all other reports are unchanged

## 3. Warning

- [ ] 3.1 Log one warning when `assertNoViolations()` passes without a pool check, and none with it

## 4. Finish

- [ ] 4.1 Repeat the four beginner mistakes from the first-use test and compare the output with the old one
- [ ] 4.2 Update README, guide and changelog
- [ ] 4.3 `mvn verify` on Windows and Linux CI, then an independent review
- [ ] 4.4 Open the pull request, set `x-pr`, archive, and let Mostafa merge
- [ ] 4.5 Release 0.2.1 in a separate change; Mostafa signs and publishes
