# Concurrent Spring Batch launches on PostgreSQL

Single-machine interoperability study, 16 December 2026. [Frozen plan](PLAN.md), commit `24d76554582ccb5cb011a83c152979aadb036b1a`. [Standalone Maven example](../../../case-studies/spring-batch/README.md).

## Measurement

All **100 of 100 trials** completed as planned (20 launches each). Every trial had one normal return and both committed-data checks passed: one job instance and one execution in `COMPLETED`. **No duplicate execution, invariant violation, unexpected error or timeout was observed.** [Raw per-attempt and per-trial output](measurement.log).

| pgrace outcome | Attempts | Observation |
|---|---:|---|
| Success | 100 | Exactly one in every trial |
| Declared rejection | 0 | Neither `JobExecutionAlreadyRunningException` nor `JobInstanceAlreadyCompleteException` |
| DB conflict | 1,900 | All `40001` serialization failures; no `40P01` deadlocks |
| Error | 0 | No `23505` or other unexpected error |

This run observed contention at the database, not the running or completed-instance rejection paths. It does not show how often either rejection occurs under other schedules. No measurement deviations or reruns.

All 1,900 losing calls threw `CannotAcquireLockException`, wrapping PostgreSQL SQLSTATE `40001`. If your application launches the same job concurrently, test how it handles database conflicts as well as Spring Batch's documented rejections. Other configurations and timings may produce different outcomes.

## Smoke check

The [smoke log](smoke.log) shows initialization with the `schema-postgresql.sql` packaged in `spring-batch-core`, followed by a launch through the proxied `SimpleJobRepository` and a read of committed instance, execution and identifying parameter rows from PostgreSQL. A temporary interceptor ran inside the actual `createJobExecution` transaction: the bound JDBC connection had auto-commit off and `SHOW transaction_isolation` returned `serializable`. The tasklet ran on the caller thread and the launch returned with `COMPLETED` already committed. Two workers independently queried PostgreSQL and saw no instance after the committed pgrace reset. The interceptor was removed before measurement.

The first unmeasured setup attempt ([log](smoke-setup.log)) stopped before creating the database: Testcontainers' compatibility check required marking the official digest-qualified image as compatible with `postgres`. This was fixed before smoke and measurement without changing the image or protocol.

## Environment and commands

- Windows 11 Pro build 26300, x86-64, Intel Core i7-8550U (4 cores / 8 threads), 11.9 GiB RAM. Docker Desktop Engine 29.5.2, Linux x86-64, 8 vCPUs and 5.7 GiB RAM.
- Eclipse Temurin 21.0.13+9, Maven 3.9.11, Spring Boot 4.2.0, Spring Batch 6.1.0, Testcontainers 2.0.5, pgJDBC 42.7.14 and JUnit Jupiter 6.1.3. Maven used a fresh separate local repository; the resolver recorded `central` for the pgrace 0.1.0 JAR and POM.
- PostgreSQL reported 17.9 (`Debian 17.9-1.pgdg12+1`). Docker resolved `postgres:17.9-bookworm` to the pinned manifest `sha256:47f917f7409eacd22fc5dfb1dee634e1b55cf0c01d1a7eb701be2227a03e0641`. Host ports were assigned dynamically. The packaged schema SHA-256 was `f2ac75cae966e4eb1cd97ee6b11f130495b7109153754a7983befb87614d6e38`.

From the pgrace root (the study also supplied `-Dmaven.repo.local` pointing to its separate cache):

```text
mvn -B --no-transfer-progress "-Dstyle.color=never" -f case-studies/spring-batch/pom.xml test
mvn -B --no-transfer-progress "-Dstyle.color=never" -f case-studies/spring-batch/pom.xml "-Dpgrace.measure=true" test
mvn -B --no-transfer-progress "-Dstyle.color=never" verify
```

The unmodified root reactor passed [`mvn verify`](root-verify.log) (29 passed, one skipped). Testcontainers cleaned up the disposable databases and reapers; `docker ps -aq --no-trunc` confirmed that none of the six container IDs recorded in the logs remained. No manual container removal was needed.

## Limits

One shared `DataSource` in one JVM, a synthetic two-second tasklet, and one PostgreSQL version. The gate does not prove SQL statement overlap. A non-winning outcome is not itself a duplicate, and the metadata invariants do not establish exactly-once business effects or exercise restarts, crashes, or separate JVMs.
