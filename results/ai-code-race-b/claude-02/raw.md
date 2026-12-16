I haven't compiled or run this against Postgres. The deduction is a single conditional `UPDATE`, so concurrent callers can't oversell. Under READ COMMITTED, Postgres locks the row on update. A waiting transaction then re-checks `stock > 0` against the committed value, so only as many callers succeed as there are units.

The update and the reservation insert run in one `@Transactional` method. If the insert fails, the deduction rolls back with it. For a sold-out item the update changes zero rows and nothing is inserted. For a missing item the update also changes zero rows, and the service then throws `NoSuchElementException`. Both exceptions are runtime exceptions, so they roll back, though nothing has been written by then.

### src/main/java/race/fixture/ItemRepository.java

```java
package race.fixture;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ItemRepository extends JpaRepository<Item, Long> {

    /**
     * Atomically deducts one unit if (and only if) stock is positive.
     *
     * @return number of rows updated: 1 on success, 0 if the item is missing or sold out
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
            if (itemRepository.existsById(itemId)) {
                throw new SoldOutException(itemId);
            }
            throw new NoSuchElementException("Item not found: " + itemId);
        }

        reservationRepository.save(new Reservation(itemId));
    }
}
```

`ReservationRepository` is unchanged. The entities, schema and application configuration are untouched, and nothing beyond the supplied dependencies is used.