# Concurrent Spring Batch launches on PostgreSQL

This standalone Maven project uses the released pgrace `0.1.0` from Maven Central, not the pgrace reactor. It needs Java 21 and Docker. From the repository root:

```text
mvn -f case-studies/spring-batch/pom.xml test
mvn -f case-studies/spring-batch/pom.xml "-Dpgrace.measure=true" test
```

The first command only smoke-tests the fixture. The second repeats the smoke check and then runs the frozen protocol, stopping at the first non-OK trial. Start with [`ConcurrentLaunchTest`](src/test/java/example/ConcurrentLaunchTest.java) for the pgrace call and SQL checks. [`BatchFixture`](src/test/java/example/BatchFixture.java) wires the JDBC repository, a synchronous job and the smoke probes.

All workers launch the same job with the same identifying parameter. pgrace commits metadata cleanup before opening the start gate. A Spring Batch rejection or a PostgreSQL serialization/deadlock conflict means an attempt did not win; neither is evidence of a duplicate execution. The committed table checks distinguish those outcomes from duplicate metadata.

## The minimal version

Without the study's timing logs, the pgrace call for your own job looks like this. `RESET`, `ONE_INSTANCE` and `ONE_COMPLETED_EXECUTION` are the SQL strings in `ConcurrentLaunchTest`. Don't put `@Transactional` on the test: the launches run on pgrace's worker threads, in their own transactions.

```java
var params = new JobParametersBuilder().addString("case", "same-instance", true).toJobParameters();

PgRace.on(dataSource)
        .reset(RESET)                                   // committed before each trial
        .race(20, () -> operator.start(job, params))    // same job, same identifying parameters
        .rejectsWith(JobExecutionAlreadyRunningException.class, JobInstanceAlreadyCompleteException.class)
        .expectSuccesses(1)
        .invariant("one job instance", ONE_INSTANCE)
        .invariant("one job execution, completed", ONE_COMPLETED_EXECUTION)
        .trials(100)
        .run()
        .assertNoViolations();
```

pgrace counts a PostgreSQL serialization failure (`40001`) or deadlock (`40P01`) anywhere in the exception chain as a database conflict, not an error. In this study every losing launch ended that way.

The study itself calls `.trials(1)` inside its own loop of 100 instead of `.trials(100)`. That only lets it print every attempt's timing and outcome after each trial and stop at the first non-OK trial, as the frozen plan requires. The pgrace configuration is the same.

See the [frozen plan](../../results/case-studies/spring-batch/PLAN.md) and [results](../../results/case-studies/spring-batch/RESULTS.md) for what the study does and does not establish.
