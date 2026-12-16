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
        if (items.takeOne(itemId) == 0) {
            if (!items.existsById(itemId)) throw new NoSuchElementException();
            throw new SoldOutException(itemId);
        }
        reservations.save(new Reservation(itemId));
    }
}
