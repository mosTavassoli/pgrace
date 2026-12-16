package race.fixture;

import jakarta.persistence.EntityNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReservationService {

    private final ItemRepository itemRepository;
    private final ReservationRepository reservationRepository;

    public ReservationService(ItemRepository itemRepository,
                              ReservationRepository reservationRepository) {
        this.itemRepository = itemRepository;
        this.reservationRepository = reservationRepository;
    }

    @Transactional
    public void reserve(long itemId) {
        // Single atomic statement: the row lock taken by UPDATE serializes
        // concurrent callers, and the "stock > 0" predicate is re-evaluated
        // against the latest committed row once the lock is acquired.
        int updated = itemRepository.decrementStockIfAvailable(itemId);

        if (updated == 0) {
            // Nothing was changed. Distinguish missing from sold out.
            if (!itemRepository.existsById(itemId)) {
                throw new EntityNotFoundException("Item not found: " + itemId);
            }
            throw new SoldOutException(itemId);
        }

        // Same transaction: if this insert fails, the deduction rolls back too.
        reservationRepository.save(new Reservation(itemId));
    }
}
