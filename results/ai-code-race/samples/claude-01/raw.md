Both files are below. I haven't compiled or run them against PostgreSQL.

**`src/main/java/race/fixture/ItemRepository.java`**

```java
package race.fixture;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ItemRepository extends JpaRepository<Item, Long> {

    /**
     * Atomically deducts one unit if, and only if, stock remains.
     * Returns the number of rows changed: 1 on success, 0 if the item is
     * missing or out of stock.
     */
    @Modifying(clearAutomatically = true)
    @Query("update Item i set i.stock = i.stock - 1 where i.id = :id and i.stock > 0")
    int decrementStockIfAvailable(@Param("id") long id);
}
```

**`src/main/java/race/fixture/ReservationService.java`**

```java
package race.fixture;

import java.util.NoSuchElementException;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReservationService {

    private final ItemRepository items;
    private final ReservationRepository reservations;

    public ReservationService(ItemRepository items, ReservationRepository reservations) {
        this.items = items;
        this.reservations = reservations;
    }

    @Transactional
    public void reserve(long itemId) {
        // Single conditional UPDATE: the row lock is taken and the stock > 0
        // predicate is re-evaluated against the latest committed row, so
        // concurrent callers can never drive stock below zero under READ COMMITTED.
        int updated = items.decrementStockIfAvailable(itemId);

        if (updated == 0) {
            // Nothing was modified, so throwing here leaves the database unchanged.
            if (items.existsById(itemId)) {
                throw new SoldOutException(itemId);
            }
            throw new NoSuchElementException("Item not found: " + itemId);
        }

        // Same transaction as the deduction: both commit, or both roll back.
        reservations.save(new Reservation(itemId));
    }
}
```

How it works:
- **Concurrency:** the deduction is one conditional `UPDATE ... SET stock = stock - 1 WHERE id = ? AND stock > 0`. PostgreSQL locks the row for that statement. A concurrent caller waits, then re-checks `stock > 0` against the committed value. This is safe under the configured `READ_COMMITTED` isolation, with no read-then-write gap and no need for retries or version columns.
- **Atomicity:** `@Transactional` wraps the deduction and the reservation insert. If the insert fails, the deduction rolls back with it.
- **Sold out:** the update changes 0 rows and the item exists, so `SoldOutException` is thrown. Nothing was written.
- **Missing item:** the update changes 0 rows and the item doesn't exist, so a `NoSuchElementException` is thrown. Nothing was written.
- **Persistence context:** `clearAutomatically = true` keeps any cached `Item` from going stale after the bulk update.