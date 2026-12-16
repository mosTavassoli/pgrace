package race.fixture;

import java.util.NoSuchElementException;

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
        // Single conditional UPDATE: the row lock is taken and the stock > 0
        // predicate is re-evaluated against the latest committed row, so
        // concurrent callers can never drive stock below zero under READ COMMITTED.
        int updated = items.decrementStockIfAvailable(itemId);

        if (updated == 0) {
            // Nothing was modified, so throwing here leaves the database unchanged.
            if (items.existsById(itemId)) {
                throw new SoldOutException(itemId);
            }
            throw new NoSuchElementException("Item not found: " + itemId);
        }

        // Same transaction as the deduction: both commit, or both roll back.
        reservations.save(new Reservation(itemId));
    }
}
