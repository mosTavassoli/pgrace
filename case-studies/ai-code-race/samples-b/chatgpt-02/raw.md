Use **pessimistic row-level locking (**`PESSIMISTIC_WRITE`**) combined with a single transaction**. This serializes concurrent reservations for the same item and ensures that the stock deduction and reservation insertion are atomic.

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
    @Query("SELECT i FROM Item i WHERE i.id = :id")
    Optional<Item> findByIdForUpdate(@Param("id") long id);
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

## **Why this implementation is correct**

### **Concurrent requests**

Hibernate translates the pessimistic write lock into a PostgreSQL locking query, typically using `SELECT ... FOR UPDATE` or an equivalent locking clause.

Consider two concurrent requests for an item with an initial stock of `1`.

Final stock

# **0**

Reservations created

# **1**

Under PostgreSQL's `READ_COMMITTED` isolation level, transaction B waits for transaction A to release the row lock and then reads the updated stock.

### **Atomicity and rollback**

Both database operations execute within the same transaction.

If reservation insertion fails, the stock deduction is rolled back. Both `SoldOutException` and `EntityNotFoundException` are unchecked exceptions and trigger Spring's default transaction rollback behavior.

### **JPA dirty checking**

An explicit call to:

```
itemRepository.save(item);
```

is unnecessary. The retrieved `Item` is a managed JPA entity. Hibernate detects the modified stock through dirty checking and persists it when the persistence context is flushed.

## **Requirements verification**

| Requirement                    | Implementation                        |
| ------------------------------ | ------------------------------------- |
| Deduct exactly one unit        | Stock decremented once                |
| Save exactly one reservation   | Single reservation insertion          |
| Prevent overselling            | Pessimistic row-level lock            |
| Handle concurrent requests     | Database-level serialization per item |
| Reject sold-out items          | `SoldOutException`                    |
| Reject missing items           | `EntityNotFoundException`             |
| Atomic deduction and insertion | `@Transactional`                      |
| Multiple application instances | Database-managed locking              |
| Additional dependencies        | None                                  |
| Entity modifications           | None                                  |
| Schema modifications           | None                                  |
| Configuration modifications    | None                                  |

## **Assumptions and limitations**

- **Missing-item behavior:** I selected `EntityNotFoundException` because the skeleton does not prescribe a specific exception.
- **Transaction boundary:** `reserve()` must be invoked through the Spring-managed proxy. With default `REQUIRED` propagation, it joins an existing transaction if one exists; otherwise, Spring commits before returning control to the caller.
- **Performance trade-off:** Concurrent requests for the same item are serialized. Requests for different items can proceed concurrently.
- **Verification:** The implementation has been reviewed for transaction and concurrency correctness but has not been compiled or executed against a PostgreSQL instance.