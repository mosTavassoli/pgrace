package race.fixture;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ItemRepository extends JpaRepository<Item, Long> {

    /**
     * Atomically deducts one unit if (and only if) stock is available.
     * PostgreSQL row-locks the item for the duration of the transaction, so concurrent
     * callers are serialized on the row, and the WHERE clause is re-evaluated against
     * the latest committed value once the lock is acquired.
     *
     * @return 1 if a unit was deducted, 0 if the item is missing or out of stock
     */
    @Modifying
    @Query("update Item i set i.stock = i.stock - 1 where i.id = :id and i.stock > 0")
    int decrementStockIfAvailable(@Param("id") long id);
}
