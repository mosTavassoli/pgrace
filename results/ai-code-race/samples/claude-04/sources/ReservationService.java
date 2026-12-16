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
        int updated = itemRepository.decrementStockIfAvailable(itemId);

        if (updated == 0) {
            // Nothing was modified, so nothing needs rolling back.
            if (!itemRepository.existsById(itemId)) {
                throw new EntityNotFoundException("Item not found: " + itemId);
            }
            throw new SoldOutException(itemId);
        }

        // Same transaction as the deduction: if this insert fails, the deduction rolls back too.
        reservationRepository.save(new Reservation(itemId));
    }
}
