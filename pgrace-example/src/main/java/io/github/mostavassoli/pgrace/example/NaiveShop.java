package io.github.mostavassoli.pgrace.example;

import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;

final class NaiveShop extends Shop {
    NaiveShop(DataSource dataSource) {
        super(dataSource);
    }

    @Override
    void takeStock(Connection connection, int itemId) throws SQLException, SoldOut {
        int stock;
        try (var select = connection.prepareStatement("SELECT stock FROM item WHERE id = ?")) {
            select.setInt(1, itemId);
            try (var rows = select.executeQuery()) {
                if (!rows.next() || (stock = rows.getInt(1)) <= 0) {
                    throw new SoldOut();
                }
            }
        }
        try (var update = connection.prepareStatement("UPDATE item SET stock = ? WHERE id = ?")) {
            update.setInt(1, stock - 1);
            update.setInt(2, itemId);
            update.executeUpdate();
        }
    }
}
