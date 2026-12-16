Use **pessimistic row-level locking (**`PESSIMISTIC_WRITE`**)** combined with a single Spring-managed transaction. PostgreSQL serializes concurrent reservations for the same item while allowing reservations for different items to proceed concurrently.

### **1.&#x20;**`ReservationService.java`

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

### **2.&#x20;**`ItemRepository.java`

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

`ReservationRepository.java` remains unchanged.

### **3. Concurrent execution**

Suppose an item has `stock = 1` and two requests arrive concurrently.

Final stock

# **0**

Reservations

# **1**

Rejected requests

# **1**

### **4. Correctness guarantees**

| Requirement                      | Implementation                            |
| -------------------------------- | ----------------------------------------- |
| Prevent overselling              | Exclusive database row lock               |
| Deduct exactly one unit          | Stock check and decrement under the lock  |
| Save exactly one reservation     | Single `save()` invocation                |
| Atomic deduction and reservation | Same `@Transactional` boundary            |
| Out-of-stock item                | `SoldOutException` before mutation        |
| Missing item                     | `EntityNotFoundException` before mutation |
| Reservation insertion failure    | Transaction rollback                      |
| Concurrent requests              | PostgreSQL row-level serialization        |
| Multiple application instances   | Database-managed locking                  |

### **5. Important implementation details**

- **JPA dirty checking:** Explicitly calling `itemRepository.save(item)` is unnecessary because the retrieved item is a managed entity. Hibernate persists its modified stock during flushing.
- **Lock lifetime:** PostgreSQL holds the pessimistic lock until the transaction commits or rolls back.
- **Transaction isolation:** The supplied `READ_COMMITTED` isolation level is sufficient when combined with pessimistic row locking.
- **Rollback:** Both `SoldOutException` and `EntityNotFoundException` are unchecked exceptions and trigger Spring's default transactional rollback behavior.
- **Transaction boundary:** When invoked through the Spring proxy without an existing transaction, the transaction commits before the method returns normally.

### **Assumptions and limitations**

I selected `EntityNotFoundException` for missing items because no dedicated exception was supplied. The implementation uses Spring's default `REQUIRED` transaction propagation, meaning an existing caller transaction would defer the commit until that outer transaction completes.

No additional dependencies, entity modifications, schema changes, or configuration changes are required. The implementation has not been executed against a live PostgreSQL instance.