Use **pessimistic row-level locking (**`PESSIMISTIC_WRITE`**) combined with a single transaction (**`@Transactional`**)**. PostgreSQL serializes concurrent reservation requests for the same item, preventing overselling and lost updates.

Only two files need to change.

## **1.&#x20;**`ItemRepository.java`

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

## **2.&#x20;**`ReservationService.java`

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

## **3. Concurrent execution**

Assume the initial stock is `1` and two concurrent requests attempt to reserve the same item.

Final stock

# **0**

Saved reservations

# **1**

Under PostgreSQL's configured `READ_COMMITTED` isolation level, transaction B waits until transaction A releases the row lock and then reads the updated stock.

## **4. Why this implementation is correct**

| Requirement                                      | Mechanism                                 |
| ------------------------------------------------ | ----------------------------------------- |
| Prevent overselling                              | `PESSIMISTIC_WRITE`                       |
| Prevent lost updates                             | Exclusive row-level locking               |
| Deduct exactly one unit                          | Stock validation under the lock           |
| Save exactly one reservation                     | Single repository `save()`                |
| Out-of-stock handling                            | `SoldOutException` before mutation        |
| Missing-item handling                            | `EntityNotFoundException` before mutation |
| Atomicity                                        | `@Transactional`                          |
| Failure during persistence                       | Transaction rollback                      |
| Concurrent requests across application instances | PostgreSQL-managed locking                |

### **Why&#x20;**`itemRepository.save(item)`**&#x20;is unnecessary**

The item returned by `findByIdForUpdate()` is a managed JPA entity.

Hibernate detects the modification through **dirty checking**:

```
item.setStock(item.getStock() - 1);
```

The corresponding SQL update is executed during flushing. Both the stock update and reservation insertion participate in the same database transaction.

If either operation fails, the transaction rolls back both changes.

### **Why&#x20;**`@Transactional`**&#x20;alone is insufficient**

Without locking, two concurrent transactions could both read stock `1`, both set it to `0`, and both insert a reservation.

The result would be:

| Metric               | Incorrect result |
| -------------------- | ---------------- |
| Initial stock        | 1                |
| Final stock          | 0                |
| Reservations created | 2                |

`READ_COMMITTED` alone does not prevent this read-modify-write race.

## **5. Implementation decisions and limitations**

- **Locking strategy:** Pessimistic locking was selected over optimistic locking because it requires no entity or schema modifications.
- **Missing-item exception:** `EntityNotFoundException` was selected because no specific exception was supplied for missing items.
- **Transaction boundary:** The implementation assumes invocation through the Spring-managed service proxy. With default `REQUIRED` propagation, an existing outer transaction determines the final commit boundary.
- **Verification:** The implementation has been reviewed against JPA and PostgreSQL transaction semantics but has not been compiled or executed against a live PostgreSQL instance.

No additional dependencies, entity modifications, schema changes, application configuration changes, JVM synchronization, or retry mechanisms are required.