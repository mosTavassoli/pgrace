package race.fixture;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ItemRepository extends JpaRepository<Item, Long> {

    /**
     * Atomically deducts one unit if (and only if) stock is available.
     *
     * @return the number of rows updated: 1 on success, 0 if the item is
     *         missing or out of stock
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update Item i set i.stock = i.stock - 1 where i.id = :id and i.stock > 0")
    int decrementStockIfAvailable(@Param("id") long id);
}
