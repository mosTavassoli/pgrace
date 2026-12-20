package booking.fixture;

import booking.harness.AttemptTrace;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.postgresql.util.PSQLException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Trusted controls only. One mode is fixed at startup. No schedule hooks or delays. */
@Service
public class BookingService {
    private final BookingRepository bookings;
    private final JdbcTemplate sql;
    private final TransactionTemplate transaction;
    private final Object local = new Object();
    private final String mode = System.getProperty("booking.control", "");

    public BookingService(BookingRepository bookings, JdbcTemplate sql, PlatformTransactionManager manager) {
        this.bookings = bookings;
        this.sql = sql;
        this.transaction = new TransactionTemplate(manager);
        if (!java.util.Set.of("unsafe", "local", "room-lock", "exclusion").contains(mode)) {
            throw new IllegalStateException("Select a trusted control");
        }
        if (mode.equals("exclusion")) {
            transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        }
    }

    public long book(long room, Instant start, Instant end) {
        if (start == null || end == null || !start.isBefore(end)) throw new InvalidInterval();
        if (mode.equals("local")) {
            synchronized (local) {
                // TransactionTemplate returns after commit, before the monitor is released.
                return attempt(room, start, end);
            }
        }
        return mode.equals("exclusion") ? bookWithExclusion(room, start, end) : attempt(room, start, end);
    }

    private long bookWithExclusion(long room, Instant start, Instant end) {
        // Catch outside TransactionTemplate: a failed attempt has already rolled back.
        for (int number = 1; ; number++) {
            long began = AttemptTrace.start(number);
            try {
                long id = attempt(room, start, end);
                AttemptTrace.end(number, began, null);
                return id;
            } catch (RuntimeException failure) {
                AttemptTrace.end(number, began, failure);
                boolean retryable = false;
                for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                    if (cause instanceof PSQLException pg && "23P01".equals(pg.getSQLState())
                            && pg.getServerErrorMessage() != null
                            && "booking_no_overlap".equals(pg.getServerErrorMessage().getConstraint())) {
                        var unavailable = new RoomUnavailable();
                        unavailable.initCause(failure);
                        throw unavailable;
                    }
                    if (cause instanceof SQLException sqlFailure) {
                        String state = sqlFailure.getSQLState();
                        retryable |= "40P01".equals(state) || "40001".equals(state);
                    }
                }
                if (!retryable || number == 3) throw failure;
            }
        }
    }

    private long attempt(long room, Instant start, Instant end) {
        return transaction.execute(status -> {
            String findRoom = mode.equals("room-lock") ? "select id from room where id = ? for update"
                    : "select id from room where id = ?";
            if (sql.queryForList(findRoom, Long.class, room).isEmpty()) throw new RoomNotFound();
            if (!mode.equals("exclusion") && Boolean.TRUE.equals(sql.queryForObject("""
                    select exists (select from booking where room_id = ? and starts_at < ? and ? < ends_at)
                    """, Boolean.class, room, OffsetDateTime.ofInstant(end, ZoneOffset.UTC),
                    OffsetDateTime.ofInstant(start, ZoneOffset.UTC)))) throw new RoomUnavailable();
            return bookings.save(new Booking(room, start, end)).getId();
        });
    }
}
