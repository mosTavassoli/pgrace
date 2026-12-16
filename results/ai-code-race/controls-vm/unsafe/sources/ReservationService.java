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
        Item item = items.findById(itemId).orElseThrow(NoSuchElementException::new);
        if (item.getStock() <= 0) throw new SoldOutException(itemId);
        item.setStock(item.getStock() - 1);
        reservations.save(new Reservation(itemId));
    }
}
