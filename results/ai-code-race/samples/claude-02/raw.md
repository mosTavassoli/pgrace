Two files change: `ItemRepository` gets an atomic decrement query, and `ReservationService` uses it. `ReservationRepository` stays as supplied. I haven't compiled or run this against PostgreSQL.

### src/main/java/race/fixture/ItemRepository.java

```java
package race.fixture;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ItemRepository extends JpaRepository<Item, Long> {

    /**
     * Atomically deducts one unit if, and only if, stock remains.
     * Returns the number of rows updated: 1 on success, 0 if the item is
     * missing or out of stock.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update Item i set i.stock = i.stock - 1 where i.id = :id and i.stock > 0")
    int decrementStockIfAvailable(@Param("id") long id);
}
```

### src/main/java/race/fixture/ReservationService.java

```java
package race.fixture;

import jakarta.persistence.EntityNotFoundException;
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
        // Single conditional UPDATE: PostgreSQL row-locks the item, and under
        // READ COMMITTED a concurrent waiter re-evaluates "stock > 0" against the
        // committed value once the lock is released. Stock can never go negative
        // and no update is lost.
        int updated = items.decrementStockIfAvailable(itemId);

        if (updated == 0) {
            // Nothing was modified, so throwing here leaves the database unchanged.
            if (!items.existsById(itemId)) {
                throw new EntityNotFoundException("Item not found: " + itemId);
            }
            throw new SoldOutException(itemId);
        }

        // Same transaction as the deduction: if this insert fails, the
        // decrement rolls back too. Both commit together on normal return.
        reservations.save(new Reservation(itemId));
    }
}
```

**Concurrency.** The deduction is one `UPDATE ... SET stock = stock - 1 WHERE id = ? AND stock > 0` statement. That avoids the read-then-write race of loading the entity, checking it and saving it. Under the configured `READ_COMMITTED` isolation, PostgreSQL takes a row lock for the update. A concurrent request waits for it, then re-checks `stock > 0` against the committed value. So N requests against stock S produce exactly `min(N, S)` reservations, with no lost updates, no negative stock, and no need for `@Version` or retries.

**Failure cases.**
- A missing item updates zero rows, and `existsById` confirms it is missing. The service throws `EntityNotFoundException` (a `RuntimeException`) and nothing is written.
- A sold-out item also updates zero rows and throws `SoldOutException`, again with no writes.
- If `save` fails after a successful deduction, the `RuntimeException` rolls back the whole `@Transactional` unit, including the deduction.

**Pool size.** The Hikari pool of 24 is not a problem here. Each request holds one connection for a short transaction, and waiters block on the row lock rather than on extra connections.