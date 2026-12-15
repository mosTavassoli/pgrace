package io.github.mostavassoli.pgrace.example;

import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;

final class FixedShop extends Shop {
    FixedShop(DataSource dataSource) {
        super(dataSource);
    }

    @Override
    void takeStock(Connection connection, int itemId) throws SQLException, SoldOut {
        try (var update = connection.prepareStatement(
                "UPDATE item SET stock = stock - 1 WHERE id = ? AND stock > 0")) {
            update.setInt(1, itemId);
            if (update.executeUpdate() == 0) {
                throw new SoldOut();
            }
        }
    }
}
