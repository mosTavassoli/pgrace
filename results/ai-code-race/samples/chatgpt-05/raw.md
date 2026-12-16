Use **pessimistic row-level locking (**`PESSIMISTIC_WRITE`**)** combined with a single `@Transactional` service method. PostgreSQL serializes concurrent reservation requests for the same item, preventing overselling and lost updates.

### **1.&#x20;**`ItemRepository.java`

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

### **2.&#x20;**`ReservationService.java`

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

`ReservationRepository.java` remains unchanged.

### **Why this implementation is concurrency-safe**

`PESSIMISTIC_WRITE` causes Hibernate to acquire a PostgreSQL row-level lock, typically through `SELECT ... FOR UPDATE` or an equivalent locking clause. The lock remains held until the transaction completes.

Consider two concurrent requests for an item with `stock = 1`.

Final database state: stock = 0, exactly one reservation committed.

### **Correctness guarantees**

| Requirement                             | Mechanism                                        |
| --------------------------------------- | ------------------------------------------------ |
| Prevent overselling                     | Exclusive row-level locking                      |
| Prevent lost updates                    | Serialized read-modify-write operations          |
| Deduct exactly one unit                 | Stock validation followed by decrement           |
| Save exactly one reservation            | Single repository save per successful invocation |
| Out-of-stock handling                   | `SoldOutException` before mutation               |
| Missing-item handling                   | `EntityNotFoundException` before mutation        |
| Atomicity                               | Single database transaction                      |
| Rollback on persistence failure         | Spring transaction management                    |
| Concurrent requests for different items | Independent row-level locks                      |
| Multiple application instances          | Database-level concurrency control               |

### **Implementation details**

- **JPA dirty checking:** Explicitly calling `itemRepository.save(item)` is unnecessary. The retrieved `Item` is a managed entity, and Hibernate automatically persists its modified stock during flushing.
- **Transaction isolation:** The supplied PostgreSQL `READ_COMMITTED` isolation level is sufficient when combined with pessimistic locking.
- **Rollback:** Both `SoldOutException` and `EntityNotFoundException` are unchecked exceptions and trigger rollback under Spring's default transaction rules.
- **Transaction boundary:** When invoked through the Spring-managed proxy without an existing transaction, `reserve()` commits before returning successfully.

### **Assumptions and limitations**

- `EntityNotFoundException` was selected because no missing-item exception was supplied.
- Default `REQUIRED` transaction propagation is used. If the caller already has an active transaction, the final commit occurs at the outer transaction boundary.
- No entities, schema, application configuration, or dependencies require modification.
- The implementation has been reviewed for transactional and concurrency correctness but has not been executed against a running PostgreSQL instance.