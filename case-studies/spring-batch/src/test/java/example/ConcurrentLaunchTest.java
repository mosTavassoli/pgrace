package example;

import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import javax.sql.DataSource;

import io.github.mostavassoli.pgrace.PgRace;
import io.github.mostavassoli.pgrace.RaceReport.Outcome;
import io.github.mostavassoli.pgrace.RaceReport.TrialResult;
import io.github.mostavassoli.pgrace.RaceReport.TrialStatus;
import org.junit.jupiter.api.Test;
import org.postgresql.util.PSQLException;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.launch.JobExecutionAlreadyRunningException;
import org.springframework.batch.core.launch.JobInstanceAlreadyCompleteException;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
@SpringBootTest(classes = BatchFixture.class, webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {"spring.batch.job.enabled=false", "spring.sql.init.mode=never",
                "spring.datasource.hikari.maximum-pool-size=24"})
class ConcurrentLaunchTest {
    static final String RESET = """
            TRUNCATE BATCH_STEP_EXECUTION_CONTEXT, BATCH_JOB_EXECUTION_CONTEXT,
                     BATCH_JOB_EXECUTION_PARAMS, BATCH_STEP_EXECUTION,
                     BATCH_JOB_EXECUTION, BATCH_JOB_INSTANCE
            """;
    static final String ONE_INSTANCE = """
            SELECT count(*) = 1 FROM BATCH_JOB_INSTANCE WHERE JOB_NAME = 'pgraceSpringBatch'
            """;
    static final String ONE_COMPLETED_EXECUTION = """
            SELECT count(*) = 1 AND count(*) FILTER (WHERE e.STATUS = 'COMPLETED') = 1
            FROM BATCH_JOB_EXECUTION e JOIN BATCH_JOB_INSTANCE i
              ON e.JOB_INSTANCE_ID = i.JOB_INSTANCE_ID
            WHERE i.JOB_NAME = 'pgraceSpringBatch'
            """;

    @Container
    static final PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse(
            "postgres:17.9-bookworm@sha256:47f917f7409eacd22fc5dfb1dee634e1b55cf0c01d1a7eb701be2227a03e0641")
            .asCompatibleSubstituteFor("postgres"))
            .withInitScript("org/springframework/batch/core/schema-postgresql.sql");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", postgres::getJdbcUrl);
        properties.add("spring.datasource.username", postgres::getUsername);
        properties.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired DataSource dataSource;
    @Autowired JobRepository repository;
    @Autowired JobOperator operator;
    @Autowired Job job;
    @Autowired BatchFixture.TaskletTrace taskletTrace;

    @Test
    void sameInstance() throws Exception {
        var params = new JobParametersBuilder().addString("case", "same-instance", true).toJobParameters();
        System.out.printf("PostgreSQL container=%s imageId=%s mappedPort=%s%n",
                postgres.getContainerId(), postgres.getContainerInfo().getImageId(), postgres.getMappedPort(5432));
        BatchFixture.smoke(dataSource, repository, operator, job, params, taskletTrace);
        if (!Boolean.getBoolean("pgrace.measure")) {
            return;
        }

        var totals = new EnumMap<Outcome, Integer>(Outcome.class);
        for (var outcome : Outcome.values()) {
            totals.put(outcome, 0);
        }
        int completed = 0;
        try {
            for (int trial = 1; trial <= 100; trial++) {
                System.out.println("Measured trial " + trial);
                var attempts = new ConcurrentLinkedQueue<String>();
                taskletTrace.events.clear();
                TrialResult result;
                try {
                    result = PgRace.on(dataSource)
                            .reset(RESET)
                            .race(20, () -> {
                                var started = Instant.now();
                                var thread = Thread.currentThread().getName();
                                String outcome = "no return";
                                try {
                                    var execution = operator.start(job, params);
                                    outcome = "returned execution=" + execution.getId() + " " + execution.getStatus();
                                } catch (Exception failure) {
                                    outcome = describe(failure);
                                    throw failure;
                                } finally {
                                    attempts.add(thread + " " + started + " .. " + Instant.now() + " " + outcome);
                                }
                            })
                            .rejectsWith(JobExecutionAlreadyRunningException.class, JobInstanceAlreadyCompleteException.class)
                            .expectSuccesses(1)
                            .invariant("one job instance", ONE_INSTANCE)
                            .invariant("one job execution, completed", ONE_COMPLETED_EXECUTION)
                            .trials(1)
                            .trialTimeout(Duration.ofSeconds(30))
                            .run().trials().getFirst();
                } finally {
                    attempts.forEach(System.out::println);
                    taskletTrace.events.forEach(System.out::println);
                }
                completed++;
                result.counts().forEach((outcome, count) -> totals.merge(outcome, count, Integer::sum));
                System.out.println(result);
                if (result.status() != TrialStatus.OK) {
                    throw new AssertionError("Stopping at measured trial " + trial + ": " + result,
                            result.firstOperationFailure());
                }
            }
        } finally {
            System.out.printf("Measured totals: %d/100 completed, %s%n", completed, totals);
        }
    }

    private static String describe(Throwable failure) {
        var parts = new java.util.StringJoiner(" -> ");
        for (var cause = failure; cause != null; cause = cause.getCause()) {
            String part = cause.getClass().getName();
            if (cause instanceof SQLException sql) {
                part += " SQLSTATE=" + sql.getSQLState();
            }
            if (cause instanceof PSQLException pg && pg.getServerErrorMessage() != null) {
                part += " constraint=" + pg.getServerErrorMessage().getConstraint();
            }
            parts.add(part);
        }
        return parts.toString();
    }
}
