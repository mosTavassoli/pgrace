package io.github.mostavassoli.pgrace.springexample;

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
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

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
