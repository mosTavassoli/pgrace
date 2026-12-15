package io.github.mostavassoli.pgrace;

import java.sql.ResultSet;
import java.sql.SQLException;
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
import javax.sql.DataSource;

import io.github.mostavassoli.pgrace.RaceReport.InvariantResult;
import io.github.mostavassoli.pgrace.RaceReport.InvariantStatus;
import io.github.mostavassoli.pgrace.RaceReport.Outcome;
import io.github.mostavassoli.pgrace.RaceReport.TrialResult;

/** A builder for a race on a disposable PostgreSQL database. Not thread-safe. */
public final class PgRace {
    private record Invariant(String name, String sql) {}

    private record OperationResult(Outcome outcome, Throwable error) {}

    private final DataSource dataSource;
    private final List<Invariant> invariants = new ArrayList<>();
    private List<Class<? extends Throwable>> rejections = List.of();
    private String resetSql;
    private int workers;
    private ThrowingRunnable operation;
    private Integer expectedSuccesses;
    private int trials = 1;
    private Duration timeout = Duration.ofSeconds(30);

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
        operation = Objects.requireNonNull(op, "operation");
        workers = n;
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
     * @param sql a query returning one row with one non-null SQL boolean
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
     * @throws RaceAbortedError if a trial cannot finish
     */
    public RaceReport run() {
        if (operation == null) {
            throw new IllegalStateException("Configure race(n, operation) before running");
        }
        if (expectedSuccesses == null && invariants.isEmpty()) {
            throw new IllegalStateException("Configure at least one invariant or expectSuccesses");
        }
        if (expectedSuccesses != null && expectedSuccesses > workers) {
            throw new IllegalStateException("Expected successes cannot exceed the worker count");
        }
        var results = new ArrayList<TrialResult>();
        for (int i = 0; i < trials; i++) {
            results.add(runTrial(i + 1, results));
        }
        return new RaceReport(results);
    }

    private TrialResult runTrial(int number, List<TrialResult> completed) {
        long start = System.nanoTime();
        long budget = TimeUnit.NANOSECONDS.convert(timeout);
        var trial = new FutureTask<>(() -> executeTrial(number, start, budget));
        Thread.ofPlatform().daemon().name("pgrace-trial-" + number).start(trial);
        try {
            return trial.get(Math.max(0, budget - (System.nanoTime() - start)), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            trial.cancel(true);
            throw timeoutFailure(number, e, completed);
        } catch (InterruptedException e) {
            trial.cancel(true);
            Thread.currentThread().interrupt();
            throw new RaceAbortedError("Trial " + number + " was interrupted. Work may still be running",
                    e, new RaceReport(completed), trials);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof TimeoutException) {
                throw timeoutFailure(number, e.getCause(), completed);
            }
            throw new RaceAbortedError("Trial " + number + " could not complete: " + e.getCause(),
                    e.getCause(), new RaceReport(completed), trials);
        }
    }

    private RaceAbortedError timeoutFailure(int number, Throwable cause, List<TrialResult> completed) {
        return new RaceAbortedError("Trial " + number + " timed out after " + timeout + ". Work may still be running",
                cause, new RaceReport(completed), trials);
    }

    private TrialResult executeTrial(int number, long start, long budget) throws Exception {
        checkTime(start, budget);
        if (resetSql != null) {
            resetData();
        }
        checkTime(start, budget);
        OperationResult[] outcomes = raceOperations(start, budget);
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
        for (var invariant : invariants) {
            checkTime(start, budget);
            results.add(checkInvariant(invariant));
        }
        checkTime(start, budget);
        return new TrialResult(number, counts, results, expectedSuccesses, firstError);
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

    private OperationResult[] raceOperations(long start, long budget) throws InterruptedException, TimeoutException {
        var ready = new CountDownLatch(workers);
        var gate = new CountDownLatch(1);
        var threads = new ArrayList<Thread>();
        var outcomes = new OperationResult[workers];
        boolean finished = false;
        try {
            for (int i = 0; i < workers; i++) {
                checkTime(start, budget);
                int index = i;
                var thread = Thread.ofPlatform().daemon().name("pgrace-worker-" + (i + 1)).unstarted(() -> {
                    ready.countDown();
                    try {
                        gate.await();
                    } catch (InterruptedException e) {
                        return;
                    }
                    try {
                        operation.run();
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
            finished = true;
            return outcomes;
        } finally {
            if (!finished) {
                threads.forEach(Thread::interrupt);
            }
        }
    }

    private InvariantResult checkInvariant(Invariant invariant) {
        try (var connection = dataSource.getConnection();
             var statement = connection.createStatement();
             var rows = statement.executeQuery(invariant.sql())) {
            return readInvariant(invariant.name(), rows);
        } catch (SQLException e) {
            return new InvariantResult(invariant.name(), InvariantStatus.ERROR, e.toString());
        }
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
