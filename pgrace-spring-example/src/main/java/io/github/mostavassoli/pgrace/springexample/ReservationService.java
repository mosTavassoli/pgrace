package io.github.mostavassoli.pgrace.springexample;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReservationService {
    private final ItemRepository items;
    private final ReservationRepository reservations;

    ReservationService(ItemRepository items, ReservationRepository reservations) {
        this.items = items;
        this.reservations = reservations;
    }

    @Transactional
    public void reserveNaive(int itemId) {
        var item = items.findById(itemId).orElseThrow(() -> new SoldOutException(itemId));
        int stock = item.getStock();
        if (stock <= 0) {
            throw new SoldOutException(itemId);
        }
        item.setStock(stock - 1); // Hibernate writes this value at flush; it does not recheck stock.
        reservations.save(new Reservation(itemId));
    }

    @Transactional
    public void reserveAtomic(int itemId) {
        if (items.takeOneIfAvailable(itemId) == 0) {
            throw new SoldOutException(itemId);
        }
        reservations.save(new Reservation(itemId));
    }
}
