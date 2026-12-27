package io.github.mostavassoli.pgrace.springexample;

import java.time.Duration;
import java.util.NoSuchElementException;
import javax.sql.DataSource;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.github.mostavassoli.pgrace.PgRace;
import io.github.mostavassoli.pgrace.RaceAbortedError;
import io.github.mostavassoli.pgrace.RaceReport;
import io.github.mostavassoli.pgrace.ThrowingRunnable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(properties = {
        "spring.datasource.hikari.maximum-pool-size=20",
        "spring.datasource.hikari.transaction-isolation=TRANSACTION_READ_COMMITTED",
        "spring.sql.init.mode=always",
        "spring.jpa.hibernate.ddl-auto=validate"
})
@Testcontainers
@Timeout(60)
class ReservationRaceTest {
    @Container
    @ServiceConnection
    static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17.9-alpine");

    @Autowired DataSource dataSource;
    @Autowired ReservationService service;

    @Test
    void atomicReservationKeepsTheBusinessRules() {
        race(() -> service.reserveAtomic(1)).assertNoViolations();
    }

    @Test
    @EnabledIfSystemProperty(named = "pgrace.demo", matches = "true")
    void demoNaiveReservationRace() {
        var report = race(() -> service.reserveNaive(1));
        System.out.println(report);
        assertEquals(0, report.errorTrials(), report::toString);
    }

    @Test
    void poolCheckIsNotFooledByLazyConnections() {
        var config = new HikariConfig();
        config.setJdbcUrl(postgres.getJdbcUrl());
        config.setUsername(postgres.getUsername());
        config.setPassword(postgres.getPassword());
        config.setMaximumPoolSize(1);
        config.setConnectionTimeout(1000);
        try (var single = new HikariDataSource(config)) {
            // The proxy hands out any number of connections, but borrows from the pool only on first use.
            var lazy = new LazyConnectionDataSourceProxy(single);
            assertThrows(RaceAbortedError.class, () -> PgRace.on(lazy).race(2, () -> {})
                    .expectSuccesses(2).checkPoolCapacity().run());
            assertEquals(0, single.getHikariPoolMXBean().getActiveConnections());
        }
    }

    @Test
    void poolCheckIsNotFooledByOneSharedConnection() {
        var shared = new SingleConnectionDataSource(postgres.getJdbcUrl(), postgres.getUsername(),
                postgres.getPassword(), true);
        try {
            assertThrows(RaceAbortedError.class, () -> PgRace.on(shared).race(2, () -> {})
                    .expectSuccesses(2).checkPoolCapacity().run());
        } finally {
            shared.destroy();
        }
    }

    @Test
    @Transactional
    void openTestTransactionIsNamedInFailures() {
        var pool = assertThrows(RaceAbortedError.class, () -> PgRace.on(dataSource).race(20, () -> {})
                .expectSuccesses(20).checkPoolCapacity().trialTimeout(Duration.ofSeconds(2)).run()).getMessage();
        assertTrue(pool.startsWith("Pool capacity check failed: got 19 of 20 connections"), pool);
        assertTrue(pool.indexOf("A Spring transaction is open") < pool.indexOf("The pool may be too small"), pool);
        assertTrue(pool.contains("A Spring transaction is open"), pool);

        var timeout = assertThrows(RaceAbortedError.class, () -> PgRace.on(dataSource)
                .race(2, () -> Thread.sleep(60_000)).expectSuccesses(2).trialTimeout(Duration.ofMillis(300)).run());
        assertTrue(timeout.getMessage().contains("A Spring transaction is open"), timeout::getMessage);

        var error = PgRace.on(dataSource).race(2, () -> { throw new NoSuchElementException("No value present"); })
                .expectSuccesses(2).run().toString();
        assertTrue(error.contains("A Spring transaction is open"), error);
    }

    @Test
    void noTransactionHintWithoutATestTransaction() {
        var error = PgRace.on(dataSource).race(2, () -> { throw new NoSuchElementException("No value present"); })
                .expectSuccesses(2).run().toString();
        assertFalse(error.contains("Spring transaction"), error);
    }

    private RaceReport race(ThrowingRunnable reserve) {
        return PgRace.on(dataSource)
                .reset("UPDATE item SET stock = 1 WHERE id = 1; DELETE FROM reservation")
                .race(20, reserve)
                .expectSuccesses(1)
                .rejectsWith(SoldOutException.class)
                .invariant("stock is 0", "SELECT stock = 0 FROM item WHERE id = 1")
                .invariant("exactly one reservation", "SELECT count(*) = 1 FROM reservation")
                .checkPoolCapacity()
                .trials(20)
                .run();
    }
}
