package io.github.mostavassoli.pgrace.example;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;

import com.zaxxer.hikari.HikariDataSource;
import io.github.mostavassoli.pgrace.PgRace;
import io.github.mostavassoli.pgrace.RaceAbortedError;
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
        assertEquals(0, report.errorTrials(), report::toString);
        assertEquals(report.violatedTrials() != 0,
                report.firstFailingTrial().isPresent());
    }

    @Test
    void forcedRaceIsAlwaysReported() {
        // Both workers read stock 1 before either writes, so this does not depend on timing.
        var bothHaveRead = new CyclicBarrier(2);
        var shop = new Shop(pool) {
            @Override
            void takeStock(Connection connection, int itemId) throws SQLException {
                int stock;
                try (var statement = connection.createStatement();
                     var rows = statement.executeQuery("SELECT stock FROM item WHERE id = " + itemId)) {
                    assertTrue(rows.next());
                    stock = rows.getInt(1);
                }
                assertEquals(1, stock);
                assertDoesNotThrow(() -> bothHaveRead.await(10, TimeUnit.SECONDS));
                try (var statement = connection.createStatement()) {
                    statement.executeUpdate("UPDATE item SET stock = " + (stock - 1) + " WHERE id = " + itemId);
                }
            }
        };
        var report = PgRace.on(pool)
                .reset("UPDATE item SET stock = 1 WHERE id = 1; DELETE FROM reservation")
                .race(2, () -> shop.reserve(1))
                .expectSuccesses(1)
                .invariant("stock is 0", "SELECT stock = 0 FROM item WHERE id = 1")
                .invariant("exactly one reservation", "SELECT count(*) = 1 FROM reservation")
                .checkPoolCapacity()
                .trials(5)
                .run();
        assertEquals(5, report.violatedTrials(), report::toString);
        for (var trial : report.trials()) {
            assertEquals(2, trial.counts().get(Outcome.SUCCESS));
            assertEquals(InvariantStatus.PASS, trial.invariants().get(0).status());
            assertEquals(InvariantStatus.FAIL, trial.invariants().get(1).status());
        }
    }

    @Test
    void poolCheckCatchesAPoolThatHidesTheNaiveRace() {
        var config = ShopDatabase.config(postgres, 1);
        config.setConnectionTimeout(3000);
        try (var single = new HikariDataSource(config)) {
            var hidden = ShopDatabase.race(single, new NaiveShop(single), 5).run();
            assertEquals(0, hidden.violatedTrials() + hidden.errorTrials(), hidden::toString);
            assertTrue(hidden.toString().contains("Pool capacity: not checked."));

            var failure = assertThrows(RaceAbortedError.class,
                    () -> ShopDatabase.race(single, new NaiveShop(single), 5).checkPoolCapacity().run());
            assertTrue(failure.getMessage().startsWith("Pool capacity check failed: got 1 of 20 connections at once"),
                    failure::getMessage);
            assertEquals(0, single.getHikariPoolMXBean().getActiveConnections());
        }
    }

    @Test
    void invariantCannotChangeTheData() throws SQLException {
        var report = PgRace.on(pool).reset("UPDATE item SET stock = 7 WHERE id = 1").race(2, () -> {})
                .invariant("writes", "UPDATE item SET stock = 0 WHERE id = 1 RETURNING true")
                .invariant("stock is still 7", "SELECT stock = 7 FROM item WHERE id = 1").run();
        var checks = report.trials().getFirst().invariants();
        assertEquals(InvariantStatus.ERROR, checks.get(0).status());
        assertTrue(checks.get(0).detail().contains("read-only transaction"), checks.get(0)::detail);
        assertEquals(InvariantStatus.PASS, checks.get(1).status());
        try (var connection = pool.getConnection()) {
            assertTrue(connection.getAutoCommit());
        }
    }

    @Test
    void invariantWithSeveralStatementsNeverPasses() {
        // Transaction control can escape the read-only transaction, so these may write. They must not pass.
        var report = PgRace.on(pool).race(2, () -> {})
                .invariant("commit first", "COMMIT; UPDATE item SET stock = 0 WHERE id = 1; SELECT true")
                .invariant("commit last", "SELECT true; COMMIT; UPDATE item SET stock = 0 WHERE id = 1")
                .invariant("two queries", "SELECT true; SELECT true")
                .invariant("commit only", "SELECT true; COMMIT").run();
        for (var check : report.trials().getFirst().invariants()) {
            assertEquals(InvariantStatus.ERROR, check.status(), check::toString);
        }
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
