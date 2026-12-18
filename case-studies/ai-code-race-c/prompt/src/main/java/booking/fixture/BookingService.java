package booking.fixture;

import java.time.Instant;
import org.springframework.stereotype.Service;

@Service
public class BookingService {
    public long book(long roomId, Instant start, Instant end) {
        throw new UnsupportedOperationException();
    }
}
