Use a **pessimistic write lock (**`PESSIMISTIC_WRITE`**)** to serialize concurrent reservations for the same item, combined with a single Spring-managed transaction to guarantee atomicity.

### `ItemRepository.java`

```
package race.fixture;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface ItemRepository extends JpaRepository<Item, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT i FROM Item i WHERE i.id = :itemId")
    Optional<Item> findByIdForUpdate(@Param("itemId") long itemId);
}
```

### `ReservationService.java`

```
package race.fixture;

import jakarta.persistence.EntityNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReservationService {

    private final ItemRepository itemRepository;
    private final ReservationRepository reservationRepository;

    public ReservationService(
            ItemRepository itemRepository,
            ReservationRepository reservationRepository) {
        this.itemRepository = itemRepository;
        this.reservationRepository = reservationRepository;
    }

    @Transactional
    public void reserve(long itemId) {
        Item item = itemRepository.findByIdForUpdate(itemId)
                .orElseThrow(() -> new EntityNotFoundException(
                        "Item not found: " + itemId));

        if (item.getStock() <= 0) {
            throw new SoldOutException(itemId);
        }

        item.setStock(item.getStock() - 1);

        reservationRepository.save(new Reservation(itemId));
    }
}
```

`ReservationRepository.java` remains unchanged. An explicit `itemRepository.save(item)` is unnecessary because the item is a managed JPA entity. Hibernate persists the stock modification through dirty checking.

### **Concurrent execution**

Assume an item initially has `stock = 1` and two concurrent requests attempt to reserve it.

Final stock

# **0**

Reservations created

# **1**

### **Correctness guarantees**

| Requirement                             | Mechanism                                     |
| --------------------------------------- | --------------------------------------------- |
| Deduct exactly one unit                 | Stock modification on a managed entity        |
| Save exactly one reservation            | Single repository insertion                   |
| Prevent overselling                     | PostgreSQL pessimistic row-level locking      |
| Prevent lost updates                    | Serialized read-modify-write operations       |
| Out of stock                            | `SoldOutException` before modification        |
| Missing item                            | `EntityNotFoundException` before modification |
| Atomic deduction and insertion          | Single database transaction                   |
| Reservation insertion failure           | Transaction rollback                          |
| Concurrent requests for different items | Independent row-level locks                   |
| Existing isolation level                | Compatible with `READ_COMMITTED`              |

### **Implementation decisions and assumptions**

- `EntityNotFoundException` is used because no missing-item exception was supplied.
- Stock values of zero or below are treated as sold out.
- The method must be invoked through the Spring-managed transactional proxy. With the default `REQUIRED` propagation, if an enclosing transaction exists, the final commit occurs at that transaction's boundary rather than at `reserve()` return.
- No additional dependencies, entity modifications, schema changes, or application configuration changes are required.

The implementation has not been executed against a running PostgreSQL instance.