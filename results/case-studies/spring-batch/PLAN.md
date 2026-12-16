# Using pgrace to test concurrent Spring Batch launches against PostgreSQL

**16 December 2026 · Private pre-registration · No runs yet.** One interoperability demonstration, not an audit or bug hunt. The docs describe separate processes; this experiment uses threads in one JVM sharing one `DataSource`.

## Contract and prediction

The [Spring Batch domain reference](https://docs.spring.io/spring-batch/reference/domain.html#jobinstance) defines identity as “JobInstance = Job + identifying JobParameters.” The [6.1.0 `JobOperator.start(Job, JobParameters)` Javadoc](https://docs.spring.io/spring-batch/reference/api/org/springframework/batch/core/launch/JobOperator.html#start(org.springframework.batch.core.job.Job,org.springframework.batch.core.job.parameters.JobParameters)) lists:

> JobExecutionAlreadyRunningException - if the JobInstance identified by the properties already has an execution running.
>
> JobInstanceAlreadyCompleteException - if the job has been run before with the same parameters and completed successfully

The [repository transaction reference](https://docs.spring.io/spring-batch/reference/job/configuring-repository.html#txConfigForJobRepository) says:

> The isolation level in the `create*` method attributes is specified separately to ensure that, when jobs are launched, if two processes try to launch the same job at the same time, only one succeeds. The default isolation level for that method is `SERIALIZABLE`, which is quite aggressive. `READ_COMMITTED` usually works equally well.

**Documented exclusivity:** Only one launch of the same `JobInstance` succeeds under concurrent launches. Use the JDBC repository at its default create isolation, **A: `SERIALIZABLE`**. The [repository reference](https://docs.spring.io/spring-batch/reference/job/configuring-repository.html#_configuring_a_resourceless_jobrepository) warns that the resourceless implementation is “not thread-safe and should not be used in any concurrent environment.”

**Fixture expectations:** Exactly one normal return, one committed instance and one execution in `COMPLETED` status. A failed execution does not necessarily violate exclusivity: a failed or stopped restartable execution may legitimately have a later execution. This fixture intends neither failures nor stops and does not test restarts. The [6.1.0 repository Javadoc](https://docs.spring.io/spring-batch/reference/api/org/springframework/batch/core/repository/JobRepository.html#createJobExecution(java.lang.String,org.springframework.batch.core.job.parameters.JobParameters)) describes atomic creation of the instance and first execution, not a promise about every loser’s exception during creation.

**No B.** The docs say `READ_COMMITTED` usually works, and the stock schema independently enforces unique `(JOB_NAME, JOB_KEY)`. Lowering isolation may change loser outcomes without producing a duplicate. It would not be an honest negative control; do not remove the constraint or try weaker settings after seeing results.

## Trial and evidence

- Use Boot without a web server and explicit `@EnableBatchProcessing` + `@EnableJdbcJobRepository` with isolation omitted. Explicitly initialize PostgreSQL using the unmodified [v6.1.0 `schema-postgresql.sql`](https://github.com/spring-projects/spring-batch/blob/v6.1.0/spring-batch-core/src/main/resources/org/springframework/batch/core/schema-postgresql.sql) from `spring-batch-core`. No startup launch, test transaction or retries; use a 24-connection pool. Before measurement, prove and log that the JDBC repository writes PostgreSQL metadata, that the live connection inside the repository create transaction reports `SERIALIZABLE`, and that a launch runs on its calling thread and returns only after `COMPLETED` is committed. Verify cleanup and remove smoke-only instrumentation before measurement.
- From pgrace’s start gate, 20 workers call synchronous `JobOperator.start` on `pgraceSpringBatch`, all with the single identifying string `case=same-instance`, no incrementer. The no-side-effect tasklet waits two seconds then succeeds; that widens the running window without extending the create transaction. Record attempt and tasklet timings and whether any running rejection was observed. Commit a reset of all six metadata tables together before each trial, retaining the sequences. Only this fixture writes to that database.
- Declare only the two quoted exceptions as rejections (pgrace matches the top-level type). SQLSTATE `40001` and `40P01` anywhere in the cause chain are acceptable non-winning outcomes **for this experiment**, classified separately by pgrace as DB conflicts, not Spring Batch rejections. Do not prescribe the mix of loser outcomes. Log loser types, SQLSTATE and constraint where available. `23505` is an unexpected error, not evidence of duplicate execution. Inspect SQL and counts even on error trials, where pgrace gives errors precedence.
- On fresh connections after workers finish, require both booleans. Filtering by job name is sufficient because the database is reset and only one parameter set is used. Counting all executions prevents a second non-completed execution from going unnoticed.

```sql
SELECT count(*) = 1 FROM BATCH_JOB_INSTANCE WHERE JOB_NAME = 'pgraceSpringBatch';

SELECT count(*) = 1 AND count(*) FILTER (WHERE e.STATUS = 'COMPLETED') = 1
FROM BATCH_JOB_EXECUTION e JOIN BATCH_JOB_INSTANCE i
  ON e.JOB_INSTANCE_ID = i.JOB_INSTANCE_ID
WHERE i.JOB_NAME = 'pgraceSpringBatch';
```

## Pins, stop rules and release

Run 100 measured trials as separate one-trial pgrace runs (30-second limit) to stop immediately. Pin Temurin 21.0.13+9, Spring Boot 4.2.0 and Spring Batch 6.1.0 (current [Boot](https://spring.io/projects/spring-boot) and [Batch](https://spring.io/projects/spring-batch); [Boot BOM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-dependencies/4.2.0/spring-boot-dependencies-4.2.0.pom): Testcontainers 2.0.5, pgJDBC 42.7.14, JUnit Jupiter 6.1.3), Central `io.github.mostavassoli:pgrace:0.1.0`, and `postgres:17.9-bookworm@sha256:47f917f7409eacd22fc5dfb1dee634e1b55cf0c01d1a7eb701be2227a03e0641` in a disposable Testcontainers PostgreSQL container with a dynamic port, never 9092 or `kt-kafka`. Record OS, CPU/cores, RAM, architecture, Docker and build-tool versions, and resolved image digest.

Stop on an invariant/count mismatch, timeout, or any unexpected error: a worker throwable not classified as a declared rejection or accepted DB conflict (including `23505`), or any reset, invariant-query or harness error. Preserve the trial and partial report; do not reuse timed-out data. Rule out wiring, parameter, cleanup, transaction or restart misuse before interpreting a mismatch. If it persists, prepare a minimal private reproducer; the owner decides next steps. No public claim about unexpected default behavior before Spring Batch maintainers see it. Abandon if the fixture and interpretation cannot be made clear within two evenings.

Deliver a short, copyable standalone Maven integration test showing parameter identity, synchronous launch, committed pgrace reset and contention versus duplicates. Keep the frozen plan, machine notes, raw data (including errors/conflicts and null results), and summary under `results/case-studies/spring-batch/`; publish only with approval.

**Limits:** One JVM, database and fixture; a start gate does not prove SQL overlap. No observed violation is not proof; this checks committed metadata, not exactly-once business effects, crash recovery, or a required exception mix.
