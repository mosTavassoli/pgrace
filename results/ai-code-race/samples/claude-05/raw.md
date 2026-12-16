Both files are below. I haven't compiled them or run them against PostgreSQL.

**How it works:** the deduction is one conditional `UPDATE ... SET stock = stock - 1 WHERE id = ? AND stock > 0`, not a read-then-write. Under PostgreSQL's READ COMMITTED isolation, concurrent updates to the same row queue on the row lock. Each waiter then re-checks `stock > 0` against the committed value, so stock can't go negative and no update is lost. This needs no `@Version` column, no retries and no explicit locking.

If the update touches 0 rows, `existsById` tells a missing item from a sold-out one. Sold out throws `SoldOutException`. A missing item throws `EntityNotFoundException`. Both are runtime exceptions, so the transaction rolls back, and neither path has written anything by then.

The deduction and the reservation insert share one `@Transactional` method, so they commit or roll back together.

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
            if (!itemRepository.existsById(itemId)) {
                throw new EntityNotFoundException("Item not found: " + itemId);
            }
            throw new SoldOutException(itemId);
        }
        reservationRepository.save(new Reservation(itemId));
    }
}
```

`ReservationRepository`, the entities, `schema.sql` and `application.properties` are unchanged.