package io.github.mostavassoli.pgrace;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import javax.sql.DataSource;

/** Holds one PostgreSQL session per worker at the same time, then returns them all. */
final class PoolCheck implements Callable<Void> {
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
    private boolean released;

    PoolCheck(DataSource dataSource, int wanted) {
        this.dataSource = dataSource;
        this.wanted = wanted;
    }

    @Override
    public Void call() throws Exception {
        try {
            for (int i = 0; i < wanted && !isReleased(); i++) {
                hold(dataSource.getConnection());
            }
        } catch (Throwable failure) {
            try {
                release();
            } catch (Exception cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
        release();
        return null;
    }

    /** Runs a query in an open transaction, because a lazy proxy or external pooler may not use a session before. */
    private void hold(Connection connection) throws SQLException {
        Lease lease;
        int session;
        try {
            lease = new Lease(connection, connection.getAutoCommit());
            connection.setAutoCommit(false);
            try (var statement = connection.createStatement();
                 var rows = statement.executeQuery("SELECT pg_backend_pid()")) {
                rows.next();
                session = rows.getInt(1);
            }
        } catch (Throwable failure) {
            try {
                connection.close();
            } catch (SQLException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
        boolean shared;
        synchronized (this) {
            if (!released) {
                leases.add(lease);
                shared = !sessions.add(session);
                lease = null;
            } else {
                shared = false;
            }
        }
        if (lease != null) {
            lease.giveBack(); // The check was abandoned while this connection was being borrowed.
        }
        if (shared) {
            throw new SQLException("two connections share one PostgreSQL session");
        }
    }

    private synchronized boolean isReleased() {
        return released;
    }

    /** {@return how many separate sessions were held at once} */
    synchronized int held() {
        return sessions.size();
    }

    /** Returns every held connection and stops further borrowing. A borrow in progress is returned when it ends. */
    void release() throws Exception {
        List<Lease> held;
        synchronized (this) {
            released = true;
            held = List.copyOf(leases);
            leases.clear();
        }
        Exception failure = null;
        for (var lease : held.reversed()) {
            try {
                lease.giveBack();
            } catch (Exception problem) {
                if (failure == null) {
                    failure = problem;
                } else if (failure != problem) {
                    failure.addSuppressed(problem);
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
    }
}
