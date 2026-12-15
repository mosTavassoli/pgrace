package io.github.mostavassoli.pgrace.example;

import java.sql.SQLException;

import com.zaxxer.hikari.HikariDataSource;
import io.github.mostavassoli.pgrace.PgRace;
import io.github.mostavassoli.pgrace.RaceReport.InvariantStatus;
import io.github.mostavassoli.pgrace.RaceReport.Outcome;
import io.github.mostavassoli.pgrace.RaceReport.TrialStatus;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(value = 45, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class ShopTest {
    private static PostgreSQLContainer postgres;
    private static HikariDataSource pool;

    @BeforeAll
    @Timeout(value = 120, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    static void start() throws SQLException {
        postgres = ShopDatabase.container();
        postgres.start();
        pool = ShopDatabase.pool(postgres);
        ShopDatabase.createSchema(pool);
    }

    @AfterAll
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    static void stop() {
        try {
            if (pool != null) {
                pool.close();
            }
        } finally {
            if (postgres != null) {
                postgres.close();
            }
        }
    }

    @Test
    void fixedShopNeverViolatesInThisRun() {
        var report = ShopDatabase.race(pool, new FixedShop(pool), 20).run();
        report.assertNoViolations();
        assertEquals(20, report.trials().size());
        assertEquals(0, report.violatedTrials());
        assertEquals(0, report.errorTrials());
        for (var trial : report.trials()) {
            assertEquals(1, trial.counts().get(Outcome.SUCCESS));
            assertEquals(19, trial.counts().get(Outcome.REJECTED));
            assertEquals(0, trial.counts().get(Outcome.ERROR));
        }
    }

    @Test
    void naiveShopRunProducesWellFormedEvidence() {
        var report = ShopDatabase.race(pool, new NaiveShop(pool), 20).run();
        assertEquals(20, report.trials().size());
        for (int i = 0; i < report.trials().size(); i++) {
            var trial = report.trials().get(i);
            assertEquals(i + 1, trial.number());
            assertEquals(4, trial.counts().size());
            assertEquals(20, trial.counts().values().stream().mapToInt(Integer::intValue).sum());
            assertEquals(2, trial.invariants().size());
        }
        assertEquals(report.violatedTrials() + report.errorTrials() != 0,
                report.firstFailingTrial().isPresent());
    }

    @Test
    void unexpectedExceptionFailsEvenWhenInvariantPasses() {
        var report = PgRace.on(pool).race(2, () -> { throw new IllegalStateException("unexpected failure"); })
                .invariant("always true", "SELECT true").run();
        var trial = report.firstFailingTrial().orElseThrow();
        assertEquals(TrialStatus.ERROR, trial.status());
        assertEquals(0, report.violatedTrials());
        assertEquals(1, report.errorTrials());
        assertEquals(2, trial.counts().get(Outcome.ERROR));
        assertEquals(InvariantStatus.PASS, trial.invariants().getFirst().status());
        assertTrue(assertThrows(AssertionError.class, report::assertNoViolations).getMessage()
                .contains("unexpected failure"));
    }

    @Test
    void nullAndBitAreNotSqlBooleans() {
        var report = PgRace.on(pool).race(2, () -> {})
                .invariant("null", "SELECT NULL::boolean")
                .invariant("bit", "SELECT B'1'").run();
        var checks = report.firstFailingTrial().orElseThrow().invariants();
        assertEquals(0, report.violatedTrials());
        assertEquals(1, report.errorTrials());
        assertEquals(InvariantStatus.ERROR, checks.get(0).status());
        assertEquals(InvariantStatus.ERROR, checks.get(1).status());
        assertThrows(AssertionError.class, report::assertNoViolations);
    }
}
