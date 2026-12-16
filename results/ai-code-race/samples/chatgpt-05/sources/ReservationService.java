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
