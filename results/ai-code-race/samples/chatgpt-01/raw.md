Use **pessimistic row-level locking (**`PESSIMISTIC_WRITE`**)** combined with a single Spring-managed transaction. This serializes concurrent reservations for the same item while allowing reservations for different items to proceed independently.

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

`ReservationRepository.java` remains unchanged.

### **Concurrency behavior**

Consider two concurrent requests for the same item with an initial stock of `1`.

Final stock

# **0**

Reservations created

# **1**

### **Why this implementation is correct**

| Requirement                             | Mechanism                                         |
| --------------------------------------- | ------------------------------------------------- |
| Prevent overselling                     | PostgreSQL exclusive row-level locking            |
| Prevent lost updates                    | Stock is read and modified while holding the lock |
| Atomic deduction and reservation        | Single `@Transactional` boundary                  |
| Out-of-stock handling                   | `SoldOutException` before any mutation            |
| Missing item handling                   | `EntityNotFoundException` before any mutation     |
| Reservation insertion failure           | Transaction rollback                              |
| Concurrent requests for different items | Independent row-level locks                       |
| Multiple application instances          | Database-level concurrency control                |

### **Important implementation details**

- **Lock duration:** PostgreSQL holds the row lock until the transaction commits or rolls back.
- **Transaction isolation:** The supplied `READ_COMMITTED` isolation level is sufficient. A waiting transaction reads the updated stock after acquiring the lock.
- **JPA dirty checking:** Calling `itemRepository.save(item)` is unnecessary because the retrieved entity is managed by the persistence context. Hibernate flushes the stock modification automatically.
- **Rollback semantics:** Both `SoldOutException` and `EntityNotFoundException` are unchecked exceptions and trigger Spring's default transaction rollback behavior.
- **Commit semantics:** When invoked through the Spring proxy without an existing surrounding transaction, the transaction commits before the caller receives a normal return. If invoked inside an existing transaction, the final commit is controlled by that surrounding transaction.

### **Implementation decisions and limitations**

- Selected pessimistic locking rather than optimistic locking or a conditional atomic SQL update.
- Selected `EntityNotFoundException` because the skeleton does not prescribe a missing-item exception.
- No additional dependencies, entity modifications, schema changes, or configuration changes are required.
- The implementation has been reviewed against the supplied skeleton but has not been compiled or executed against PostgreSQL.