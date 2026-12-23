package io.github.mostavassoli.pgrace.example;

import java.sql.SQLException;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.github.mostavassoli.pgrace.PgRace;
import org.testcontainers.postgresql.PostgreSQLContainer;

final class ShopDatabase {
    static final String IMAGE = "postgres:17.9-alpine";
    static final int POOL_SIZE = 20;
    static final String ISOLATION = "TRANSACTION_READ_COMMITTED";
    static final int WORKERS = 20;

    private ShopDatabase() {}

    static PostgreSQLContainer container() {
        return new PostgreSQLContainer(IMAGE);
    }

    static HikariDataSource pool(PostgreSQLContainer postgres) {
        return new HikariDataSource(config(postgres, POOL_SIZE));
    }

    static HikariConfig config(PostgreSQLContainer postgres, int size) {
        var config = new HikariConfig();
        config.setJdbcUrl(postgres.getJdbcUrl());
        config.setUsername(postgres.getUsername());
        config.setPassword(postgres.getPassword());
        config.setMaximumPoolSize(size);
        config.setTransactionIsolation(ISOLATION);
        return config;
    }

    static void createSchema(HikariDataSource pool) throws SQLException {
        try (var connection = pool.getConnection(); var statement = connection.createStatement()) {
            statement.execute("""
                    CREATE TABLE item(id int PRIMARY KEY, stock int NOT NULL);
                    CREATE TABLE reservation(id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                                             item_id int NOT NULL REFERENCES item(id));
                    INSERT INTO item(id, stock) VALUES (1, 1)
                    """);
        }
    }

    static PgRace race(HikariDataSource pool, Shop shop, int trials) {
        return PgRace.on(pool)
                .reset("UPDATE item SET stock = 1 WHERE id = 1; DELETE FROM reservation")
                .race(WORKERS, () -> shop.reserve(1))
                .expectSuccesses(1)
                .rejectsWith(SoldOut.class)
                .invariant("stock is 0", "SELECT stock = 0 FROM item WHERE id = 1")
                .invariant("exactly one reservation", "SELECT count(*) = 1 FROM reservation")
                .trials(trials);
    }
}
