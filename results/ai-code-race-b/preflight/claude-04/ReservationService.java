package race.fixture;

import java.util.NoSuchElementException;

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
            // Nothing was changed by the update, so no rollback concerns here.
            if (!itemRepository.existsById(itemId)) {
                throw new NoSuchElementException("Item not found: " + itemId);
            }
            throw new SoldOutException(itemId);
        }

        // Same transaction as the deduction: both commit, or both roll back.
        reservationRepository.save(new Reservation(itemId));
    }
}
