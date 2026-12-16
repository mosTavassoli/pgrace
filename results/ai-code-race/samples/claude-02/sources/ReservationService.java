package race.fixture;

import jakarta.persistence.EntityNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReservationService {

    private final ItemRepository items;
    private final ReservationRepository reservations;

    public ReservationService(ItemRepository items, ReservationRepository reservations) {
        this.items = items;
        this.reservations = reservations;
    }

    @Transactional
    public void reserve(long itemId) {
        // Single conditional UPDATE: PostgreSQL row-locks the item, and under
        // READ COMMITTED a concurrent waiter re-evaluates "stock > 0" against the
        // committed value once the lock is released. Stock can never go negative
        // and no update is lost.
        int updated = items.decrementStockIfAvailable(itemId);

        if (updated == 0) {
            // Nothing was modified, so throwing here leaves the database unchanged.
            if (!items.existsById(itemId)) {
                throw new EntityNotFoundException("Item not found: " + itemId);
            }
            throw new SoldOutException(itemId);
        }

        // Same transaction as the deduction: if this insert fails, the
        // decrement rolls back too. Both commit together on normal return.
        reservations.save(new Reservation(itemId));
    }
}
