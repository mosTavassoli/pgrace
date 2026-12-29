package io.github.mostavassoli.pgrace;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;

import io.github.mostavassoli.pgrace.RaceReport.InvariantResult;
import io.github.mostavassoli.pgrace.RaceReport.InvariantStatus;
import io.github.mostavassoli.pgrace.RaceReport.Outcome;
import io.github.mostavassoli.pgrace.RaceReport.TrialResult;

/** A builder for a race on a disposable PostgreSQL database. Not thread-safe. */
public final class PgRace {
    private record Invariant(String name, String sql) {}

    private record OperationResult(Outcome outcome, Throwable error) {}

    /** Waits before a delayed start. */
    interface Waiter {
        void await(long nanos) throws InterruptedException;
    }

    private final DataSource dataSource;
    private final List<Invariant> invariants = new ArrayList<>();
    private List<Class<? extends Throwable>> rejections = List.of();
    private String resetSql;
    private int workers;
    private List<ThrowingRunnable> operations = List.of();
    private Integer expectedSuccesses;
    private Integer minimumSuccesses;
    private Integer expectedRejections;
    private Integer expectedConflicts;
    private boolean checkPool;
    private boolean springTransaction;
    private int trials = 1;
    private Duration timeout = Duration.ofSeconds(30);
    private Duration maxDelay = Duration.ZERO;
    Waiter waiter = TimeUnit.NANOSECONDS::sleep; // Tests replace it.

    private PgRace(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
    }

    /**
     * Creates a race for a disposable database.
     * @param dataSource the data source for reset and invariant queries
     * @return the race builder
     */
    public static PgRace on(DataSource dataSource) {
        return new PgRace(dataSource);
    }

    /**
     * Sets SQL to run and commit before each trial, on a separate connection.
     * @param sql one or more reset statements
     * @return this builder
     */
    public PgRace reset(String sql) {
        resetSql = nonBlank(sql, "reset SQL");
        return this;
    }

    /**
     * Runs the same operation once per worker in each trial.
     * @param n number of concurrent workers, at least two
     * @param op the operation; it must finish its own transaction before returning
     * @return this builder
     */
    public PgRace race(int n, ThrowingRunnable op) {
        if (n < 2) {
            throw new IllegalArgumentException("Race needs at least two workers");
        }
        operations = Collections.nCopies(n, Objects.requireNonNull(op, "operation"));
        workers = n;
        return this;
    }

    /**
     * Runs different operations at the same time, one worker for each, in every trial. Pass an operation twice to
     * run it on two workers. Replaces an earlier {@code race} call.
     * @param first an operation; like the others, it must finish its own transaction before returning
     * @param second another operation
     * @param more further operations, if any
     * @return this builder
     */
    public PgRace race(ThrowingRunnable first, ThrowingRunnable second, ThrowingRunnable... more) {
        var all = new ArrayList<ThrowingRunnable>();
        all.add(Objects.requireNonNull(first, "operation"));
        all.add(Objects.requireNonNull(second, "operation"));
        for (var op : more) {
            all.add(Objects.requireNonNull(op, "operation"));
        }
        operations = List.copyOf(all);
        workers = all.size();
        return this;
    }

    /**
     * Sets the exact number of successful operations expected per trial.
     * @param count expected number of operations that return normally
     * @return this builder
     */
    public PgRace expectSuccesses(int count) {
        if (count < 0) {
            throw new IllegalArgumentException("Expected successes cannot be negative");
        }
        expectedSuccesses = count;
        return this;
    }

    /**
     * Sets the minimum number of successful operations expected per trial. Use this when the exact number can vary.
     * Reported like an invariant. Not checked in a trial where an operation errored.
     * @param count minimum number of operations that return normally, at least one
     * @return this builder
     */
    public PgRace expectAtLeastSuccesses(int count) {
        if (count < 1) {
            throw new IllegalArgumentException("Minimum successes must be at least one");
        }
        minimumSuccesses = count;
        return this;
    }

    /**
     * Sets the exact number of declared business rejections expected per trial.
     * Reported like an invariant. Not checked in a trial where an operation errored.
     * A positive count needs {@link #rejectsWith}; otherwise {@link #run} throws {@link IllegalStateException}.
     * @param count expected number of operations that throw a type declared in {@link #rejectsWith}
     * @return this builder
     */
    public PgRace expectRejections(int count) {
        if (count < 0) {
            throw new IllegalArgumentException("Expected rejections cannot be negative");
        }
        expectedRejections = count;
        return this;
    }

    /**
     * Sets the exact number of database conflicts (deadlocks and serialization failures) expected per trial.
     * Reported like an invariant. Not checked in a trial where an operation errored.
     * @param count expected number of conflicts; use zero if callers must never see one
     * @return this builder
     */
    public PgRace expectDbConflicts(int count) {
        if (count < 0) {
            throw new IllegalArgumentException("Expected database conflicts cannot be negative");
        }
        expectedConflicts = count;
        return this;
    }

    /**
     * Checks, once before the first trial, that the data source can give each worker its own PostgreSQL session at the
     * same time. A smaller pool can serialize the operations and hide a race. If the check fails, the run is aborted.
     * The check has the same time limit as a trial. After a timeout, pgrace waits up to one more second for the held
     * connections to be returned. A blocked JDBC call can outlive that.
     *
     * <p>This only helps if the operations use the same data source. It cannot tell how many connections each
     * operation needs, and a passing check does not prove that any SQL overlapped.
     * @return this builder
     */
    public PgRace checkPoolCapacity() {
        checkPool = true;
        return this;
    }

    /**
     * Replaces the list of expected business rejection types.
     * @param types types matched against the thrown exception, not its causes
     * @return this builder
     */
    @SafeVarargs
    public final PgRace rejectsWith(Class<? extends Throwable>... types) {
        var copy = new ArrayList<Class<? extends Throwable>>();
        for (var type : types) {
            copy.add(Objects.requireNonNull(type, "rejection type"));
        }
        rejections = List.copyOf(copy);
        return this;
    }

    /**
     * Adds a rule to check against committed data after each trial.
     * @param name label for the rule in the report
     * @param sql a query returning one row with one non-null SQL boolean; it runs in a read-only transaction
     *            that is rolled back. This guards against mistakes; SQL with its own transaction control can escape it
     * @return this builder
     */
    public PgRace invariant(String name, String sql) {
        invariants.add(new Invariant(nonBlank(name, "invariant name"), nonBlank(sql, "invariant SQL")));
        return this;
    }

    /**
     * Sets how many trials to run (one by default).
     * @param count number of trials, at least one
     * @return this builder
     */
    public PgRace trials(int count) {
        if (count < 1) {
            throw new IllegalArgumentException("At least one trial is required");
        }
        trials = count;
        return this;
    }

    /**
     * Also tries different start times. This can find a race that a common start misses because one operation does more
     * work before its risky read than the other. Odd trials still start both workers together. Even trials delay one of
     * them, sometimes the first operation and sometimes the second. The planned delays are the same in every run; the
     * real ones can be a little longer.
     *
     * <p>Needs exactly two workers and at least two trials. Use many trials, for example 200. A pass is still not proof.
     * @param maxDelay the longest planned delay, at least one millisecond and shorter than the trial timeout. About the
     *                 duration of the slower operation is a good start
     * @return this builder
     */
    public PgRace spreadStarts(Duration maxDelay) {
        Objects.requireNonNull(maxDelay, "maxDelay");
        if (maxDelay.compareTo(Duration.ofMillis(1)) < 0) {
            throw new IllegalArgumentException("Longest delay must be at least 1 ms");
        }
        this.maxDelay = maxDelay;
        return this;
    }

    /**
     * Sets the time limit for each trial, including reset and invariant queries.
     * @param duration a positive time limit (30 seconds by default)
     * @return this builder
     */
    public PgRace trialTimeout(Duration duration) {
        Objects.requireNonNull(duration, "duration");
        if (duration.isZero() || duration.isNegative()) {
            throw new IllegalArgumentException("Trial timeout must be positive");
        }
        timeout = duration;
        return this;
    }

    /**
     * Runs the configured trials.
     * @return the completed trial results
     * @throws IllegalStateException if the configuration is incomplete or its expected outcomes are impossible
     * @throws RaceAbortedError if the pool check fails or a trial cannot finish
     */
    public RaceReport run() {
        if (operations.isEmpty()) {
            throw new IllegalStateException("Configure race(...) before running");
        }
        if (invariants.isEmpty() && expectedSuccesses == null && minimumSuccesses == null
                && expectedRejections == null && expectedConflicts == null) {
            throw new IllegalStateException("Configure at least one invariant or expected outcome");
        }
        if (expectedSuccesses != null && minimumSuccesses != null) {
            throw new IllegalStateException("Use either expectSuccesses or expectAtLeastSuccesses, not both");
        }
        if (expectedSuccesses != null && expectedSuccesses > workers) {
            throw new IllegalStateException("Expected successes cannot exceed the worker count");
        }
        long expected = 0;
        for (var count : new Integer[] { expectedSuccesses, minimumSuccesses, expectedRejections, expectedConflicts }) {
            expected += count == null ? 0 : count;
        }
        if (expected > workers) {
            throw new IllegalStateException("Expected outcomes cannot exceed the worker count");
        }
        boolean rejectionsKnown = expectedRejections != null || rejections.isEmpty(); // None declared means zero.
        if (expectedSuccesses != null && rejectionsKnown && expectedConflicts != null && expected != workers) {
            throw new IllegalStateException("Expected successes, rejections and conflicts must add up to the worker count");
        }
        if (expectedRejections != null && expectedRejections > 0 && rejections.isEmpty()) {
            throw new IllegalStateException("Declare the expected rejection types with rejectsWith");
        }
        if (!maxDelay.isZero()) {
            if (workers != 2) {
                throw new IllegalStateException("spreadStarts needs exactly two workers");
            }
            if (trials < 2) {
                throw new IllegalStateException("spreadStarts needs at least two trials");
            }
            if (maxDelay.compareTo(timeout) >= 0) {
                throw new IllegalStateException("The longest delay must be shorter than the trial timeout");
            }
        }
        springTransaction = Hints.springTransactionOpen();
        if (checkPool) {
            verifyPoolCapacity();
        }
        var results = new ArrayList<TrialResult>();
        for (int i = 0; i < trials; i++) {
            results.add(runTrial(i + 1, results));
        }
        return report(results);
    }

    private RaceReport report(List<TrialResult> results) {
        return new RaceReport(results, checkPool ? workers : 0, resetSql == null, springTransaction, maxDelay);
    }

    private void verifyPoolCapacity() {
        var check = new PoolCheck(dataSource, workers);
        var task = new FutureTask<>(check);
        daemon("pgrace-pool-check", task).start();
        try {
            task.get(TimeUnit.NANOSECONDS.convert(timeout), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            throw abandonPoolCheck(check, task, "timed out after " + timeout, e);
        } catch (InterruptedException e) {
            var failure = abandonPoolCheck(check, task, "interrupted", e);
            Thread.currentThread().interrupt();
            throw failure;
        } catch (ExecutionException e) {
            throw poolFailure(check, check.borrowing(), e.getCause().toString(), e.getCause());
        }
    }

    private RaceAbortedError abandonPoolCheck(PoolCheck check, FutureTask<Void> task, String reason, Exception cause) {
        boolean borrowing = check.borrowing(); // Before the interrupt can end the borrow.
        check.abandon(() -> task.cancel(true), cause);
        return poolFailure(check, borrowing, reason, cause);
    }

    private RaceAbortedError poolFailure(PoolCheck check, boolean borrowing, String reason, Throwable cause) {
        int held = check.held();
        // Hikari throws SQLTransientConnectionException when no connection becomes free in time.
        boolean ranOut = borrowing && held > 0 && held < workers
                && (cause instanceof TimeoutException || cause instanceof SQLTransientConnectionException);
        var hints = (springTransaction ? Hints.SPRING_TRANSACTION : "") + (ranOut ? Hints.SMALL_POOL : "");
        return new RaceAbortedError("Pool capacity check failed: got " + held + " of " + workers
                + " connections at once (" + reason + ")"
                + (held < workers ? ". A pool smaller than the worker count can hide a race" : ""),
                cause, new RaceReport(List.of(), 0), trials, hints);
    }

    private TrialResult runTrial(int number, List<TrialResult> completed) {
        long start = System.nanoTime();
        long budget = TimeUnit.NANOSECONDS.convert(timeout);
        var abandoned = new AtomicBoolean();
        var trial = new FutureTask<>(() -> executeTrial(number, abandoned, start, budget));
        daemon("pgrace-trial-" + number, trial).start();
        try {
            return trial.get(Math.max(0, budget - (System.nanoTime() - start)), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            abandoned.set(true); // Before the interrupt, so that a delayed worker cannot start in between.
            trial.cancel(true);
            throw timeoutFailure(number, e, completed);
        } catch (InterruptedException e) {
            abandoned.set(true);
            trial.cancel(true);
            Thread.currentThread().interrupt();
            throw new RaceAbortedError("Trial " + number + " was interrupted. Work may still be running",
                    e, report(completed), trials, "");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof TimeoutException) {
                throw timeoutFailure(number, e.getCause(), completed);
            }
            throw new RaceAbortedError("Trial " + number + " could not complete: " + e.getCause(),
                    e.getCause(), report(completed), trials, "");
        }
    }

    private RaceAbortedError timeoutFailure(int number, Throwable cause, List<TrialResult> completed) {
        var partial = report(completed);
        boolean addHint = springTransaction && !partial.toString().contains(Hints.SPRING_TRANSACTION);
        return new RaceAbortedError("Trial " + number + " timed out after " + timeout + ". Work may still be running",
                cause, partial, trials, addHint ? Hints.SPRING_TRANSACTION : "");
    }

    private TrialResult executeTrial(int number, AtomicBoolean abandoned, long start, long budget) throws Exception {
        checkTime(start, budget);
        if (resetSql != null) {
            resetData();
        }
        checkTime(start, budget);
        OperationResult[] outcomes = raceOperations(plannedDelay(number, maxDelay), abandoned, start, budget);
        var counts = new EnumMap<Outcome, Integer>(Outcome.class);
        for (var outcome : Outcome.values()) {
            counts.put(outcome, 0);
        }
        Throwable firstError = null;
        for (var result : outcomes) {
            counts.merge(result.outcome(), 1, Integer::sum);
            if (firstError == null && result.outcome() == Outcome.ERROR) {
                firstError = result.error();
            }
        }
        var results = new ArrayList<InvariantResult>();
        if (counts.get(Outcome.ERROR) == 0) {
            // With errors the counts are incomplete, and the trial is already reported as an error.
            if (minimumSuccesses != null) {
                results.add(expectation("at least " + minimumSuccesses + " successful",
                        counts.get(Outcome.SUCCESS) >= minimumSuccesses));
            }
            if (expectedRejections != null) {
                results.add(expectation("exactly " + expectedRejections + " rejected",
                        counts.get(Outcome.REJECTED).equals(expectedRejections)));
            }
            if (expectedConflicts != null) {
                results.add(expectation("exactly " + expectedConflicts + " DB conflicts",
                        counts.get(Outcome.DB_CONFLICT).equals(expectedConflicts)));
            }
        }
        for (var invariant : invariants) {
            checkTime(start, budget);
            results.add(checkInvariant(invariant));
        }
        checkTime(start, budget);
        return new TrialResult(number, counts, results, expectedSuccesses, firstError);
    }

    private static InvariantResult expectation(String name, boolean met) {
        return new InvariantResult(name, met ? InvariantStatus.PASS : InvariantStatus.FAIL, "");
    }

    private void resetData() throws SQLException {
        try (var connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try (var statement = connection.createStatement()) {
                statement.execute(resetSql);
                connection.commit();
            } catch (SQLException e) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackError) {
                    e.addSuppressed(rollbackError);
                }
                throw e;
            }
        }
    }

    /**
     * Zero in odd trials. Over many trials, the even ones cover the range evenly, between {@code -max} and {@code max}, using the golden ratio.
     * @return nanoseconds by which the second worker starts later; if negative, the first worker does
     */
    static long plannedDelay(int trial, Duration max) {
        if (trial % 2 != 0) {
            return 0;
        }
        double position = trial / 2 * 0.6180339887498949 % 1;
        return (long) ((2 * position - 1) * TimeUnit.NANOSECONDS.convert(max));
    }

    /** @param delay see {@link #plannedDelay} */
    private OperationResult[] raceOperations(long delay, AtomicBoolean abandoned, long start, long budget)
            throws InterruptedException, TimeoutException {
        var ready = new CountDownLatch(workers);
        var gate = new CountDownLatch(1);
        var threads = new ArrayList<Thread>();
        var outcomes = new OperationResult[workers];
        boolean finished = false;
        try {
            for (int i = 0; i < workers; i++) {
                checkTime(start, budget);
                int index = i;
                long wait = i == 0 ? -delay : i == 1 ? delay : 0; // Negative: the other worker waits.
                var thread = daemon("pgrace-worker-" + (i + 1), () -> {
                    ready.countDown();
                    try {
                        gate.await();
                        if (wait > 0) {
                            waiter.await(wait);
                            if (abandoned.get() || System.nanoTime() - start >= budget) {
                                return;
                            }
                        }
                    } catch (InterruptedException e) {
                        return;
                    }
                    try {
                        operations.get(index).run();
                        outcomes[index] = new OperationResult(Outcome.SUCCESS, null);
                    } catch (Throwable failure) {
                        var outcome = classify(failure, rejections);
                        outcomes[index] = new OperationResult(outcome, outcome == Outcome.ERROR ? failure : null);
                    }
                });
                threads.add(thread);
                thread.start();
            }
            ready.await();
            checkTime(start, budget);
            gate.countDown();
            for (var thread : threads) {
                thread.join();
            }
            checkTime(start, budget); // A worker that woke up too late has no outcome.
            finished = true;
            return outcomes;
        } finally {
            if (!finished) {
                threads.forEach(Thread::interrupt);
            }
        }
    }

    private InvariantResult checkInvariant(Invariant invariant) {
        try (var connection = dataSource.getConnection()) {
            boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            InvariantResult result;
            try {
                result = queryReadOnly(connection, invariant);
            } catch (Throwable failure) {
                cleanUp(failure, () -> endTransaction(connection, autoCommit));
                throw failure;
            }
            endTransaction(connection, autoCommit);
            return result;
        } catch (SQLException e) {
            var detail = new StringBuilder(e.toString());
            for (var cleanup : e.getSuppressed()) {
                detail.append("; cleanup also failed: ").append(cleanup);
            }
            return new InvariantResult(invariant.name(), InvariantStatus.ERROR, detail.toString());
        }
    }

    private static InvariantResult queryReadOnly(Connection connection, Invariant invariant) throws SQLException {
        try (var statement = connection.createStatement()) {
            // Plain SQL, because drivers and pools may ignore Connection.setReadOnly.
            statement.execute("SET TRANSACTION READ ONLY");
            try (var rows = statement.executeQuery(invariant.sql())) {
                return readInvariant(invariant.name(), rows);
            }
        }
    }

    /** {@return a new daemon thread that has not been started} */
    static Thread daemon(String name, Runnable task) {
        var thread = new Thread(task, name);
        thread.setDaemon(true);
        return thread;
    }

    /** Runs a cleanup step after a failure, without letting a second failure replace the first. */
    static void cleanUp(Throwable failure, ThrowingRunnable step) {
        try {
            step.run();
        } catch (Throwable problem) {
            if (problem != failure) {
                failure.addSuppressed(problem);
            }
        }
    }

    private static void endTransaction(Connection connection, boolean autoCommit) throws SQLException {
        connection.rollback();
        connection.setAutoCommit(autoCommit);
    }

    static InvariantResult readInvariant(String name, ResultSet rows) throws SQLException {
        var columns = rows.getMetaData();
        if (columns.getColumnCount() != 1) {
            return new InvariantResult(name, InvariantStatus.ERROR, "Expected exactly one column");
        }
        if (!rows.next()) {
            return new InvariantResult(name, InvariantStatus.ERROR, "Expected one row, got none");
        }
        Object value = rows.getObject(1);
        String type = columns.getColumnTypeName(1);
        if (!(value instanceof Boolean result) || !("bool".equals(type) || "boolean".equals(type))) {
            return new InvariantResult(name, InvariantStatus.ERROR, "Expected a non-null SQL boolean");
        }
        if (rows.next()) {
            return new InvariantResult(name, InvariantStatus.ERROR, "Expected one row, got more than one");
        }
        return new InvariantResult(name, result ? InvariantStatus.PASS : InvariantStatus.FAIL, "");
    }

    static Outcome classify(Throwable failure, List<Class<? extends Throwable>> rejections) {
        var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
        for (var cause = failure; cause != null && seen.add(cause); cause = cause.getCause()) {
            if (cause instanceof SQLException sql
                    && ("40P01".equals(sql.getSQLState()) || "40001".equals(sql.getSQLState()))) {
                return Outcome.DB_CONFLICT;
            }
        }
        return rejections.stream().anyMatch(type -> type.isInstance(failure)) ? Outcome.REJECTED : Outcome.ERROR;
    }

    private static void checkTime(long start, long budget) throws InterruptedException, TimeoutException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedException();
        }
        if (System.nanoTime() - start >= budget) {
            throw new TimeoutException();
        }
    }

    private static String nonBlank(String value, String label) {
        if (Objects.requireNonNull(value, label).isBlank()) {
            throw new IllegalArgumentException(label + " must not be blank");
        }
        return value;
    }
}
