The fix is a single conditional `UPDATE` that does the stock check and the deduction in one statement, so concurrent callers can't oversell. I haven't compiled or run these files.

On PostgreSQL under READ_COMMITTED, the `UPDATE` takes a row lock. A concurrent caller waits for it, then re-evaluates `stock > 0` against the committed row. This avoids the lost update you'd get from read, check, then write. Using `@Version` or pessimistic locking would add retries or a read lock for no benefit.

### src/main/java/race/fixture/ItemRepository.java

```java
package race.fixture;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ItemRepository extends JpaRepository<Item, Long> {

    /**
     * Atomically deducts one unit if (and only if) stock remains.
     * Returns the number of rows changed: 1 on success, 0 if the item is
     * missing or out of stock.
     */
    @Modifying
    @Query("update Item i set i.stock = i.stock - 1 where i.id = :id and i.stock > 0")
    int decrementStockIfAvailable(@Param("id") long id);
}
```

### src/main/java/race/fixture/ReservationService.java

```java
package race.fixture;

import java.util.NoSuchElementException;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReservationService {

    private final ItemRepository itemRepository;
    private final ReservationRepository reservationRepository;

    public ReservationService(ItemRepository itemRepository,
                              ReservationRepository reservationRepository) {
        this.itemRepository = itemRepository;
        this.reservationRepository = reservationRepository;
    }

    @Transactional
    public void reserve(long itemId) {
        int updated = itemRepository.decrementStockIfAvailable(itemId);

        if (updated == 0) {
            // Nothing was changed by the update, so no rollback concerns here.
            if (!itemRepository.existsById(itemId)) {
                throw new NoSuchElementException("Item not found: " + itemId);
            }
            throw new SoldOutException(itemId);
        }

        // Same transaction as the deduction: both commit, or both roll back.
        reservationRepository.save(new Reservation(itemId));
    }
}
```

- **Sold out:** the update matches 0 rows and the item exists, so `SoldOutException` is thrown. Nothing was written, and the unchecked exception rolls the transaction back anyway.
- **Missing item:** the update matches 0 rows and `existsById` is false, so it throws `NoSuchElementException`. Nothing was written. The `reservation.item_id` foreign key would also reject an insert for a missing item.
- **Commit together:** the deduction and the reservation insert share one `@Transactional` boundary. If the insert fails, the deduction rolls back with it.
- **Left unchanged:** the entities, `schema.sql` and `application.properties`, and no new dependencies.