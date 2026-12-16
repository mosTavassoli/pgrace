package example;

import java.time.Instant;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;

import io.github.mostavassoli.pgrace.PgRace;
import org.aopalliance.intercept.MethodInterceptor;
import org.springframework.aop.framework.Advised;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.configuration.annotation.EnableBatchProcessing;
import org.springframework.batch.core.configuration.annotation.EnableJdbcJobRepository;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.repository.support.SimpleJobRepository;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.infrastructure.repeat.RepeatStatus;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootConfiguration
@EnableAutoConfiguration
@EnableBatchProcessing
@EnableJdbcJobRepository
class BatchFixture {
    @Bean
    PlatformTransactionManager transactionManager(DataSource dataSource) {
        return new JdbcTransactionManager(dataSource);
    }

    @Bean
    TaskletTrace taskletTrace() {
        return new TaskletTrace();
    }

    @Bean
    Job job(JobRepository repository, PlatformTransactionManager transactionManager, TaskletTrace trace) {
        var step = new StepBuilder("pause", repository).tasklet((contribution, context) -> {
            trace.thread.set(Thread.currentThread());
            trace.events.add("tasklet enter " + Thread.currentThread().getName() + " " + Instant.now());
            try {
                Thread.sleep(2_000);
                return RepeatStatus.FINISHED;
            } finally {
                trace.events.add("tasklet exit " + Thread.currentThread().getName() + " " + Instant.now());
            }
        }, transactionManager).build();
        return new JobBuilder("pgraceSpringBatch", repository).start(step).build();
    }

    static final class TaskletTrace {
        final AtomicReference<Thread> thread = new AtomicReference<>();
        final ConcurrentLinkedQueue<String> events = new ConcurrentLinkedQueue<>();
    }

    static void smoke(DataSource dataSource, JobRepository repository, JobOperator operator, Job job,
                      JobParameters params, TaskletTrace trace) throws Exception {
        var advised = assertInstanceOf(Advised.class, repository);
        assertEquals(SimpleJobRepository.class, advised.getTargetClass());
        var createIsolation = new AtomicReference<String>();
        // Append after the repository's transaction advice, only for this unmeasured launch.
        MethodInterceptor probe = invocation -> {
            if (invocation.getMethod().getName().equals("createJobExecution")) {
                var connection = DataSourceUtils.getConnection(dataSource);
                try {
                    assertTrue(DataSourceUtils.isConnectionTransactional(connection, dataSource));
                    assertFalse(connection.getAutoCommit());
                    try (var stmt = connection.createStatement();
                         var row = stmt.executeQuery("SHOW transaction_isolation")) {
                        assertTrue(row.next());
                        createIsolation.set(row.getString(1));
                        assertEquals("serializable", createIsolation.get());
                    }
                } finally {
                    DataSourceUtils.releaseConnection(connection, dataSource);
                }
            }
            return invocation.proceed();
        };
        advised.addAdvice(probe);
        try {
            var execution = operator.start(job, params);
            assertEquals("serializable", createIsolation.get());
            assertSame(Thread.currentThread(), trace.thread.get());
            assertEquals(BatchStatus.COMPLETED, execution.getStatus());
        } finally {
            assertTrue(advised.removeAdvice(probe));
        }
        var sql = new JdbcTemplate(dataSource);
        assertEquals(Boolean.TRUE, sql.queryForObject(ConcurrentLaunchTest.ONE_INSTANCE, Boolean.class));
        assertEquals(Boolean.TRUE, sql.queryForObject(ConcurrentLaunchTest.ONE_COMPLETED_EXECUTION, Boolean.class));
        String identity = sql.queryForObject("""
                SELECT PARAMETER_NAME || '=' || PARAMETER_VALUE FROM BATCH_JOB_EXECUTION_PARAMS
                WHERE IDENTIFYING = 'Y'
                """, String.class);
        assertEquals("case=same-instance", identity);
        PgRace.on(dataSource).reset(ConcurrentLaunchTest.RESET)
                .race(2, () -> assertEquals(0L, sql.queryForObject("SELECT count(*) FROM BATCH_JOB_INSTANCE", Long.class)))
                .expectSuccesses(2).run().assertNoViolations();
        System.out.printf("Smoke PASS: repository=%s, server=%s, create=%s, identifying=%s, "
                        + "same-thread launch returned after committed COMPLETED, committed pgrace reset%n",
                advised.getTargetClass().getSimpleName(), sql.queryForObject("SHOW server_version", String.class),
                createIsolation.get(), identity);
    }
}
