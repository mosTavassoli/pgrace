package io.github.mostavassoli.pgrace;

import java.sql.SQLException;
import java.util.Collections;
import java.util.IdentityHashMap;

/** Short advice about likely setup mistakes. A hint never changes the result of a run. */
final class Hints {
    static final String SPRING_TRANSACTION = "\nHint: A Spring transaction is open on the test thread. If it comes from "
            + "@Transactional on the test, remove it: it can hold connections and locks, and the workers cannot see its "
            + "uncommitted data.";
    static final String SMALL_POOL = "\nHint: The pool may be too small. Use a larger one (Spring Boot: "
            + "spring.datasource.hikari.maximum-pool-size) or fewer workers.";
    static final String REJECTION = "\nHint: If this is an expected business refusal, declare it with rejectsWith(...). "
            + "If a framework wrapped it, unwrap only that refusal first.";
    static final String RESET = "\nHint: No reset is set. If the trials share data, restore it with reset(...).";

    private Hints() {}

    /** {@return whether Spring reports an open transaction on this thread; false without Spring} */
    static boolean springTransactionOpen() {
        try {
            var type = Class.forName("org.springframework.transaction.support.TransactionSynchronizationManager",
                    false, Thread.currentThread().getContextClassLoader());
            return Boolean.TRUE.equals(type.getMethod("isActualTransactionActive").invoke(null));
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            return false; // Only a hint depends on this.
        }
    }

    /** {@return whether an operation failure could be a business refusal, so not an {@code Error} or a database error} */
    static boolean maybeRefusal(Throwable failure) {
        if (!(failure instanceof Exception)) {
            return false;
        }
        var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
        for (var cause = failure; cause != null && seen.add(cause); cause = cause.getCause()) {
            if (cause instanceof SQLException) {
                return false;
            }
        }
        return true;
    }
}
