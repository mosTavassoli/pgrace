package booking.harness;

import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;

/** Diagnostic-only correlation between a transport caller and its transaction attempts. */
public final class AttemptTrace {
    private static final boolean ENABLED = Boolean.getBoolean("booking.diagnostic");
    private static final ThreadLocal<Caller> CALLER = new ThreadLocal<>();

    private record Caller(String jvm, int trial, int id) {}

    static void enter(String jvm, int trial, int id) {
        if (ENABLED) CALLER.set(new Caller(jvm, trial, id));
    }

    static void leave() {
        if (ENABLED) CALLER.remove();
    }

    public static long start(int attempt) {
        if (!ENABLED) return 0;
        var caller = CALLER.get();
        if (caller == null) return 0;
        System.out.printf("utc=%s trial=%d caller=%d jvm=%s stage=attempt-start attempt=%d%n",
                Instant.now(), caller.trial(), caller.id(), caller.jvm(), attempt);
        return System.nanoTime();
    }

    public static void end(int attempt, long start, Throwable failure) {
        if (start == 0) return;
        long microseconds = (System.nanoTime() - start) / 1_000;
        var caller = CALLER.get();
        var states = new ArrayList<String>();
        var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
        for (var cause = failure; cause != null && seen.add(cause); cause = cause.getCause()) {
            if (cause instanceof SQLException sql && sql.getSQLState() != null) states.add(sql.getSQLState());
        }
        System.out.printf("utc=%s trial=%d caller=%d jvm=%s stage=attempt-end attempt=%d duration_us=%d sqlstates=%s outcome=%s%n",
                Instant.now(), caller.trial(), caller.id(), caller.jvm(), attempt, microseconds,
                states.isEmpty() ? "-" : String.join(",", states),
                failure == null ? "commit" : failure.getClass().getName());
    }

    private AttemptTrace() {}
}
