Use **pessimistic write locking (**`PESSIMISTIC_WRITE`**)** combined with a Spring-managed transaction. PostgreSQL serializes concurrent reservation requests for the same item through a database row-level lock.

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

## **Why this implementation is correct**

### **Concurrent requests**

Consider two concurrent transactions attempting to reserve an item with an initial stock of `1`.

Final stock

# **0**

Reservations created

# **1**

Under PostgreSQL's configured `READ_COMMITTED` isolation level, transaction B waits for transaction A to release its row lock and then reads the updated stock.

### **Transaction atomicity**

`@Transactional` places the stock deduction and reservation insertion inside the same database transaction.

If either operation fails, both changes are rolled back. Both `SoldOutException` and `EntityNotFoundException` are unchecked exceptions and therefore trigger Spring's default rollback behavior.

### **JPA dirty checking**

An explicit call to `itemRepository.save(item)` is unnecessary.

The retrieved `Item` is a managed JPA entity. Hibernate detects the modification made through `setStock()` and generates the corresponding SQL update when the persistence context is flushed.

## **Requirements verification**

| Requirement                    | Implementation                        |
| ------------------------------ | ------------------------------------- |
| Deduct exactly one unit        | Stock decremented once                |
| Save exactly one reservation   | Single `save()` invocation            |
| Prevent overselling            | Pessimistic row-level locking         |
| Out of stock                   | `SoldOutException`                    |
| Missing item                   | `EntityNotFoundException`             |
| Atomic deduction and insertion | `@Transactional`                      |
| Concurrent requests            | Database-level serialization per item |
| Multiple application instances | Supported                             |
| Entity changes                 | None                                  |
| Schema changes                 | None                                  |
| Configuration changes          | None                                  |
| Additional dependencies        | None                                  |

**Implementation decisions and limitations:** Pessimistic locking and `EntityNotFoundException` were selected because the skeleton does not prescribe a concurrency strategy or missing-item exception. The transaction uses Spring's default `REQUIRED` propagation, so when invoked inside an existing transaction, the final commit occurs at the outer transaction boundary. The service must be invoked through its Spring-managed proxy. The implementation has been reviewed logically but not executed against PostgreSQL.