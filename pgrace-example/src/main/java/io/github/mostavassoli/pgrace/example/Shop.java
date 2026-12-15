package io.github.mostavassoli.pgrace.example;

import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;

abstract class Shop {
    private final DataSource dataSource;

    Shop(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    final void reserve(int itemId) throws SQLException, SoldOut {
        try (var connection = dataSource.getConnection()) {
            connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            connection.setAutoCommit(false);
            try {
                takeStock(connection, itemId);
                try (var insert = connection.prepareStatement("INSERT INTO reservation(item_id) VALUES (?)")) {
                    insert.setInt(1, itemId);
                    insert.executeUpdate();
                }
                connection.commit();
            } catch (SQLException | SoldOut | RuntimeException e) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackError) {
                    rollbackError.addSuppressed(e);
                    throw rollbackError;
                }
                throw e;
            }
        }
    }

    abstract void takeStock(Connection connection, int itemId) throws SQLException, SoldOut;
}
