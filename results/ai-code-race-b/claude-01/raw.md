I haven't compiled or run this against PostgreSQL. The service deducts stock with one conditional `UPDATE`, so the database does the check and the decrement together. A read-then-write approach (`findById`, `setStock(stock - 1)`, save) would let concurrent transactions oversell under READ_COMMITTED.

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

    /**
     * Deducts one unit of stock and records a reservation, atomically.
     *
     * @throws SoldOutException   if the item exists but has no stock left
     * @throws NoSuchElementException if the item does not exist
     */
    @Transactional
    public void reserve(long itemId) {
        int updated = itemRepository.decrementStockIfAvailable(itemId);
        if (updated == 0) {
            // Nothing was modified; distinguish "missing" from "sold out".
            if (!itemRepository.existsById(itemId)) {
                throw new NoSuchElementException("Item not found: " + itemId);
            }
            throw new SoldOutException(itemId);
        }
        // Flush so any constraint failure surfaces here and rolls back the deduction too.
        reservationRepository.saveAndFlush(new Reservation(itemId));
    }
}
```

- **Concurrency:** Under READ_COMMITTED, a second transaction updating the same row waits for the first to commit or roll back. It then re-checks `stock > 0` against the committed value. The last unit can therefore be taken only once, and stock never goes negative.
- **Atomicity:** The deduction and the reservation insert share one `@Transactional` boundary. If the insert fails, the deduction rolls back with it.
- **Sold out or missing:** Both cases throw before any write happens, so the database is unchanged. A missing item throws `NoSuchElementException`, an unchecked exception that rolls back the transaction.
- **Lock timing:** The row lock is held until commit and the insert comes straight after the update. The window is short, and the pool size of 24 isn't a problem.