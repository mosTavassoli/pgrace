### `src/main/java/race/fixture/ItemRepository.java`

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

### `src/main/java/race/fixture/ReservationService.java`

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

### **Why this implementation is correct**

`PESSIMISTIC_WRITE` acquires a PostgreSQL row-level lock before reading and modifying the item's stock. Concurrent reservation requests for the same item are serialized until the current transaction commits or rolls back.

Concurrent requests — initial stock: 1

Final stock

# **0**

Reservations created

# **1**

| Requirement                             | Implementation                                  |
| --------------------------------------- | ----------------------------------------------- |
| Prevent overselling                     | Pessimistic database row locking                |
| Prevent lost updates                    | Stock read and modification under the same lock |
| Atomic deduction and reservation        | Single `@Transactional` boundary                |
| Out-of-stock handling                   | `SoldOutException` before modification          |
| Missing item handling                   | `EntityNotFoundException` before modification   |
| Reservation insertion failure           | Transaction rollback                            |
| Multiple application instances          | Database-level locking                          |
| Concurrent requests for different items | Independent row locks                           |

### **Implementation decisions**

- **Pessimistic locking:** Compatible with the supplied PostgreSQL `READ_COMMITTED` isolation level. No optimistic-locking version column or retry mechanism is required.
- **JPA dirty checking:** Explicitly calling `itemRepository.save(item)` is unnecessary because the retrieved entity is managed within the transaction. Hibernate persists the stock modification during flushing.
- **Missing item:** `EntityNotFoundException` was selected because the skeleton does not supply a dedicated exception.
- **Transaction propagation:** Uses Spring's default `REQUIRED` propagation. When invoked through the Spring proxy without an existing transaction, both changes commit before the caller receives a normal return. If an outer transaction exists, both changes participate in that transaction and commit together at its boundary.

`ReservationRepository`, entities, schema, dependencies, and application configuration remain unchanged.

**Verification limitation:** The implementation has been reviewed for transactional and concurrency correctness but has not been compiled or executed against PostgreSQL.