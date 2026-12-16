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
     * missing or sold out.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update Item i set i.stock = i.stock - 1 where i.id = :id and i.stock > 0")
    int decrementStockIfAvailable(@Param("id") long id);
}
```

**`src/main/java/race/fixture/ReservationService.java`**

```java
package race.fixture;

import jakarta.persistence.EntityNotFoundException;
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
        // Single conditional UPDATE: PostgreSQL row-locks the item, so concurrent
        // callers serialize here, and under READ COMMITTED a waiting caller
        // re-evaluates "stock > 0" against the committed value after the lock is released.
        int updated = itemRepository.decrementStockIfAvailable(itemId);

        if (updated == 0) {
            // Nothing was changed by the UPDATE; distinguish missing from sold out.
            if (!itemRepository.existsById(itemId)) {
                throw new EntityNotFoundException("Item not found: " + itemId);
            }
            throw new SoldOutException(itemId);
        }

        // Same transaction as the deduction: both commit, or both roll back.
        reservationRepository.save(new Reservation(itemId));
    }
}
```

**Why it holds up under concurrency:**
- **No lost updates or overselling:** reading the item, checking its stock and writing it back would race under `READ COMMITTED`. The stock check and the decrement are instead a single SQL `UPDATE ... WHERE stock > 0`. PostgreSQL locks the row for that statement. A concurrent caller waits, then re-checks the condition against the committed value. Stock can't go below zero, and the number of successful reservations equals the initial stock.
- **Atomic commit:** `@Transactional` wraps the deduction and the reservation insert. If the insert fails, the deduction rolls back too.
- **Sold out:** the `UPDATE` matched no rows, so nothing changed. `SoldOutException` is a `RuntimeException`, so the transaction rolls back and the database is untouched.
- **Missing item:** the `UPDATE` also matches nothing, and `existsById` returns false. The method throws `EntityNotFoundException` before anything is written. The supplied code doesn't name an exception for this case, so that choice is mine.
- **Connection pool:** each call holds one connection for one short transaction, so the 24-connection pool can't deadlock itself.

The entities, schema and `application.properties` are unchanged, and I used no dependencies beyond the supplied ones. `ReservationRepository` didn't need changes, so I left it out.