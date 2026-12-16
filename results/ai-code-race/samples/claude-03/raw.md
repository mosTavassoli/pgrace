Both files are below. I haven't compiled or run them against the skeleton.

The deduction is one atomic conditional `UPDATE` (`stock = stock - 1 WHERE id = ? AND stock > 0`) instead of a read-then-write. Concurrent requests for the same item queue on the row lock, and PostgreSQL re-checks `stock > 0` against the latest committed row. That is correct under the configured `READ_COMMITTED`, so stock can't go negative and no update is lost. No version column or retry loop is needed.

If the update touches 0 rows, the service checks whether the item exists. A missing item throws `NoSuchElementException`, and an existing item with no stock throws `SoldOutException`. Nothing has been written in either case. The reservation insert runs in the same `@Transactional` method, so a failure there rolls back the deduction.

### src/main/java/race/fixture/ItemRepository.java

```java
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
        // Single atomic statement: the row lock serializes concurrent callers,
        // and the stock > 0 predicate is re-evaluated against the latest
        // committed row, so stock can never go below zero.
        int updated = itemRepository.decrementStockIfAvailable(itemId);

        if (updated == 0) {
            // Nothing was changed; distinguish missing item from sold out.
            if (!itemRepository.existsById(itemId)) {
                throw new NoSuchElementException("Item not found: " + itemId);
            }
            throw new SoldOutException(itemId);
        }

        // Same transaction: if this insert fails, the deduction rolls back too.
        reservationRepository.save(new Reservation(itemId));
    }
}
```

`ReservationRepository` is unchanged, and so are the entities, schema and configuration.