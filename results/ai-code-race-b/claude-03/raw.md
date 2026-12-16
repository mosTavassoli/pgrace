I haven't compiled or run this against the skeleton. The stock deduction is a single conditional `UPDATE ... WHERE stock > 0` run in the same transaction as the reservation insert. Under `READ_COMMITTED` the row lock makes the check and decrement atomic, so concurrent callers can't oversell, and no extra locking or retry logic is needed.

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
        // Single atomic statement: the row lock taken by UPDATE serializes
        // concurrent callers, and the "stock > 0" predicate is re-evaluated
        // against the latest committed row once the lock is acquired.
        int updated = itemRepository.decrementStockIfAvailable(itemId);

        if (updated == 0) {
            // Nothing was changed. Distinguish missing from sold out.
            if (!itemRepository.existsById(itemId)) {
                throw new EntityNotFoundException("Item not found: " + itemId);
            }
            throw new SoldOutException(itemId);
        }

        // Same transaction: if this insert fails, the deduction rolls back too.
        reservationRepository.save(new Reservation(itemId));
    }
}
```

- **Failure cases:** `SoldOutException` and `EntityNotFoundException` are both unchecked, so Spring rolls the transaction back. In both cases the failing `UPDATE` matched zero rows, so nothing had changed anyway.
- **Missing item:** it throws `jakarta.persistence.EntityNotFoundException`, which ships with the JPA starter, so no new dependency is needed.
- **Entities, schema and configuration:** I left them unchanged.
- **`ReservationRepository`:** unchanged, so I didn't repeat it.