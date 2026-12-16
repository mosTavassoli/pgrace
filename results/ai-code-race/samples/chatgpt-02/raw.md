Use **pessimistic row-level locking (**`PESSIMISTIC_WRITE`**)** combined with a single Spring-managed transaction. PostgreSQL will serialize concurrent reservation requests for the same item while allowing requests for different items to proceed independently.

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

`ReservationRepository.java` remains unchanged. No modifications to entities, schema, dependencies, or application configuration are required.

## **Why this implementation is correct**

### **Concurrent execution**

`PESSIMISTIC_WRITE` causes Hibernate to acquire a PostgreSQL row-level lock equivalent to `SELECT ... FOR UPDATE`.

Consider two concurrent requests for an item with an initial stock of `1`.

Final stock

# **0**

Reservations created

# **1**

Under PostgreSQL's configured `READ_COMMITTED` isolation level, transaction B waits for transaction A to release the lock and then reads the updated row.

### **Atomicity and rollback**

Both operations execute within the same database transaction. If inserting the reservation fails, the stock deduction is rolled back.

An explicit `itemRepository.save(item)` is unnecessary because the retrieved `Item` is a managed JPA entity. Hibernate's dirty-checking mechanism automatically persists its modified stock during flush.

Both `SoldOutException` and `EntityNotFoundException` are unchecked exceptions and therefore trigger Spring's default transactional rollback behavior.

### **Requirements verification**

| Requirement                    | Implementation                        |
| ------------------------------ | ------------------------------------- |
| Deduct exactly one unit        | `setStock(getStock() - 1)`            |
| Create exactly one reservation | `reservationRepository.save()`        |
| Prevent overselling            | Pessimistic row-level lock            |
| Out-of-stock handling          | `SoldOutException`                    |
| Missing-item handling          | `EntityNotFoundException`             |
| Atomic deduction and insertion | `@Transactional`                      |
| Concurrent requests            | Database-level serialization per item |
| Multiple application instances | Supported through PostgreSQL locking  |
| Schema changes                 | None                                  |
| Additional dependencies        | None                                  |

### **Assumptions and limitations**

- `EntityNotFoundException` was selected because the skeleton does not specify a missing-item exception.
- `reserve()` must be invoked through the Spring-managed transactional proxy.
- With the default `REQUIRED` transaction propagation, a standalone invocation commits before returning. If invoked inside an existing transaction, both changes commit together when the enclosing transaction commits.
- The implementation has been reviewed for transactional and concurrency correctness but has not been compiled or integration-tested against a running PostgreSQL instance.