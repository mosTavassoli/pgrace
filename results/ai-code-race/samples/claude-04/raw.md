I haven't compiled or run this against Postgres. I only changed `ItemRepository` and `ReservationService`.

The deduction is one conditional `UPDATE ... WHERE stock > 0`. Postgres locks the row, and under READ COMMITTED a concurrent transaction that was waiting on the lock re-checks `stock > 0` against the committed value. So stock can't go below zero and no unit is sold twice, with no read-then-write window. It needs no explicit lock or retry loop.

### src/main/java/race/fixture/ItemRepository.java

```java
package race.fixture;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ItemRepository extends JpaRepository<Item, Long> {

    /**
     * Atomically deducts one unit if any is left.
     *
     * @return 1 if a unit was deducted, 0 if the item is missing or out of stock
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
            // Nothing was modified, so nothing needs rolling back.
            if (!itemRepository.existsById(itemId)) {
                throw new EntityNotFoundException("Item not found: " + itemId);
            }
            throw new SoldOutException(itemId);
        }

        // Same transaction as the deduction: if this insert fails, the deduction rolls back too.
        reservationRepository.save(new Reservation(itemId));
    }
}
```

- **Atomic commit:** `@Transactional` puts the update and the insert in one transaction. Any runtime exception, including `SoldOutException`, rolls back.
- **Sold out vs. missing:** when the update touches 0 rows, `existsById` tells the two cases apart. A missing item throws `EntityNotFoundException`, and an item with no stock throws `SoldOutException`. Neither case has written anything.
- **Persistence context:** `clearAutomatically` keeps stale `Item` instances out of the persistence context after the bulk update. `flushAutomatically` flushes pending changes first.