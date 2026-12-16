package race.harness;

import java.sql.SQLException;
import java.util.NoSuchElementException;

import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.PersistenceException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.CannotCreateTransactionException;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static race.harness.ReservationRaceTest.isMissingItemFailure;

class MissingItemFailureTest {
    @Test
    void acceptsEntityNotFoundAndNoSuchElement() {
        assertTrue(isMissingItemFailure(new EntityNotFoundException("Item missing")));
        assertTrue(isMissingItemFailure(new NoSuchElementException("Item missing")));
    }

    @Test
    void rejectsDatabaseAndInfrastructureFailures() {
        assertFalse(isMissingItemFailure(new SQLException("Database unavailable")));
        assertFalse(isMissingItemFailure(new DataAccessResourceFailureException("Data source unavailable")));
        assertFalse(isMissingItemFailure(new PersistenceException("JPA failure")));
        assertFalse(isMissingItemFailure(new CannotCreateTransactionException("Could not begin transaction")));
    }

    @Test
    void rejectsNestedInfrastructureFailuresEvenInEntityNotFound() {
        assertFalse(isMissingItemFailure(new EntityNotFoundException("Item missing",
                new IllegalStateException(new SQLException("Database unavailable")))));
        assertFalse(isMissingItemFailure(new EntityNotFoundException("Item missing",
                new DataAccessResourceFailureException("Data source unavailable"))));
        assertFalse(isMissingItemFailure(new EntityNotFoundException("Item missing",
                new PersistenceException("JPA failure"))));
    }
}
