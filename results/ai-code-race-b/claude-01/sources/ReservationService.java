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

    /**
     * Deducts one unit of stock and records a reservation, atomically.
     *
     * @throws SoldOutException   if the item exists but has no stock left
     * @throws NoSuchElementException if the item does not exist
     */
    @Transactional
    public void reserve(long itemId) {
        int updated = itemRepository.decrementStockIfAvailable(itemId);
        if (updated == 0) {
            // Nothing was modified; distinguish "missing" from "sold out".
            if (!itemRepository.existsById(itemId)) {
                throw new NoSuchElementException("Item not found: " + itemId);
            }
            throw new SoldOutException(itemId);
        }
        // Flush so any constraint failure surfaces here and rolls back the deduction too.
        reservationRepository.saveAndFlush(new Reservation(itemId));
    }
}
