package io.github.mostavassoli.pgrace;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import javax.sql.DataSource;

/** Holds one PostgreSQL session per worker at the same time, then returns them all. */
final class PoolCheck implements Callable<Void> {
    private static final Duration CLEANUP_WAIT = Duration.ofSeconds(1);

    private record Lease(Connection connection, boolean autoCommit) {
        void giveBack() throws SQLException {
            try (connection) {
                connection.rollback();
                connection.setAutoCommit(autoCommit);
            }
        }
    }

    private final DataSource dataSource;
    private final int wanted;
    private final List<Lease> leases = new ArrayList<>();
    private final Set<Integer> sessions = new HashSet<>();
    private boolean ended;
    private volatile boolean borrowing;

    PoolCheck(DataSource dataSource, int wanted) {
        this.dataSource = dataSource;
        this.wanted = wanted;
    }

    @Override
    public Void call() throws Exception {
        Throwable failure = null;
        try {
            for (int i = 0; i < wanted && !hasEnded(); i++) {
                borrowing = true;
                var connection = dataSource.getConnection();
                borrowing = false;
                hold(connection);
            }
        } catch (Throwable problem) {
            failure = problem;
        }
        failure = giveBack(end(), failure);
        if (failure instanceof Error error) {
            throw error;
        }
        if (failure != null) {
            throw (Exception) failure;
        }
        return null;
    }

    private void hold(Connection connection) throws Exception {
        if (hasEnded()) {
            connection.close();
            return;
        }
        if (isHeld(connection)) {
            throw shared(); // The first lease returns it.
        }
        Lease lease = null;
        boolean kept = false;
        try {
            lease = new Lease(connection, connection.getAutoCommit());
            int session = openSession(connection);
            synchronized (this) {
                if (!ended) {
                    if (!sessions.add(session)) {
                        throw shared();
                    }
                    leases.add(lease);
                    kept = true;
                }
            }
        } catch (Throwable failure) {
            PgRace.cleanUp(failure, lease == null ? connection::close : lease::giveBack);
            throw failure;
        }
        if (!kept) {
            lease.giveBack();
        }
    }

    /** Queries in an open transaction, because a lazy proxy or external pooler may not use a session before that. */
    private static int openSession(Connection connection) throws SQLException {
        connection.setAutoCommit(false);
        try (var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT pg_backend_pid()")) {
            rows.next();
            return rows.getInt(1);
        }
    }

    private static SQLException shared() {
        return new SQLException("two connections share one PostgreSQL session");
    }

    private synchronized boolean isHeld(Connection connection) {
        return leases.stream().anyMatch(lease -> lease.connection() == connection);
    }

    private synchronized boolean hasEnded() {
        return ended;
    }

    /** {@return how many separate sessions were held at once} */
    synchronized int held() {
        return sessions.size();
    }

    /** {@return whether the check is waiting for a connection, or failed to get one} */
    boolean borrowing() {
        return borrowing;
    }

    /** Stops further borrowing and hands over the held connections, so only one thread returns each of them. */
    private synchronized List<Lease> end() {
        ended = true;
        var held = List.copyOf(leases);
        leases.clear();
        return held;
    }

    private static Throwable giveBack(List<Lease> held, Throwable failure) {
        for (int i = held.size() - 1; i >= 0; i--) {
            var lease = held.get(i);
            if (failure != null) {
                PgRace.cleanUp(failure, lease::giveBack);
                continue;
            }
            try {
                lease.giveBack();
            } catch (Throwable problem) {
                failure = problem;
            }
        }
        return failure;
    }

    /**
     * Ends the check while a borrow may still be blocked. Held connections are returned on another thread, because
     * returning one can block too. The caller waits for that only briefly. A late borrow is closed when it arrives.
     * @param interruptChecker interrupts the checking thread; called after the check is marked as ended
     * @param reason gets failures from returning the held connections, if they finish in time
     */
    void abandon(Runnable interruptChecker, Throwable reason) {
        var held = end();
        interruptChecker.run();
        var failures = new Throwable[1];
        var cleanup = PgRace.daemon("pgrace-pool-cleanup", () -> failures[0] = giveBack(held, null));
        cleanup.start();
        try {
            cleanup.join(CLEANUP_WAIT.toMillis());
            if (cleanup.isAlive()) {
                reason.addSuppressed(new IllegalStateException("Connections are still being returned"));
            } else if (failures[0] != null) {
                reason.addSuppressed(failures[0]);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
