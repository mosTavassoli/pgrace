Use **pessimistic write locking (**`PESSIMISTIC_WRITE`**) combined with a single transaction (**`@Transactional`**)**. PostgreSQL serializes concurrent reservation requests for the same item through a database-level row lock.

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

`ReservationRepository.java` remains unchanged. No entity, schema, dependency, or application configuration changes are required.

## **3. Concurrency behavior**

Consider two concurrent requests for the same item with an initial stock of `1`.

Final stock

# **0**

Reservations created

# **1**

Under PostgreSQL's `READ_COMMITTED` isolation level, transaction B waits for transaction A to release its row lock and then reads the updated stock.

## **4. Correctness guarantees**

| Requirement                                      | Mechanism                                 |
| ------------------------------------------------ | ----------------------------------------- |
| Prevent overselling                              | `PESSIMISTIC_WRITE` row-level locking     |
| Prevent lost updates                             | Serialized access to the same item        |
| Atomic deduction and reservation                 | Single `@Transactional` boundary          |
| Out-of-stock handling                            | `SoldOutException` before mutation        |
| Missing item handling                            | `EntityNotFoundException` before mutation |
| Reservation insertion failure                    | Transaction rollback                      |
| Concurrent requests across application instances | Database-level locking                    |
| Persist stock deduction                          | JPA dirty checking                        |

## **5. Implementation details**

**Explicit&#x20;**`itemRepository.save(item)`**&#x20;is unnecessary.** The retrieved `Item` is a managed JPA entity. Hibernate detects the stock modification through dirty checking and flushes it before transaction commit.

`READ_COMMITTED`**&#x20;alone is insufficient.** Without locking, two transactions could both read stock `1`, both deduct one unit, and both create reservations.

`synchronized`**&#x20;is unnecessary.** JVM-level synchronization would not protect against concurrent requests handled by different application instances.

**Both exceptions trigger rollback.** `SoldOutException` and `EntityNotFoundException` are unchecked exceptions, which trigger Spring's default transactional rollback behavior.

## **6. Assumptions and limitations**

- `reserve()` is invoked through the Spring-managed transactional proxy.
- With the default `REQUIRED` propagation, if an existing transaction calls `reserve()`, the actual commit occurs at the outer transaction boundary.
- `EntityNotFoundException` was selected because the skeleton does not specify a missing-item exception.
- The implementation has been reviewed for transactional and concurrency correctness but has not been executed against a PostgreSQL integration test.

For standalone calls through the Spring proxy, a successful return means both database changes have committed.