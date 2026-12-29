package io.github.mostavassoli.pgrace;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;

import io.github.mostavassoli.pgrace.RaceReport.InvariantResult;
import io.github.mostavassoli.pgrace.RaceReport.InvariantStatus;
import io.github.mostavassoli.pgrace.RaceReport.Outcome;
import io.github.mostavassoli.pgrace.RaceReport.TrialResult;
import io.github.mostavassoli.pgrace.RaceReport.TrialStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class PgRaceTest {
    private static final DataSource UNUSED = proxy(DataSource.class, (p, method, args) -> {
        throw new AssertionError("Unexpected call to " + method.getName());
    });

    @ParameterizedTest
    @ValueSource(strings = {"40P01", "40001"})
    void recognizesConflictsDeepInCauseChainBeforeBusinessRejections(String sqlState) {
        var exception = new IllegalArgumentException(new SQLException("wrapped",
                "22000", new SQLException("conflict", sqlState)));
        assertEquals(Outcome.DB_CONFLICT, PgRace.classify(exception, List.of(IllegalArgumentException.class)));
    }

    @Test
    void classifiesOnlyDeclaredBusinessRejectionsAndConflicts() {
        assertEquals(Outcome.REJECTED, PgRace.classify(new IllegalArgumentException(), List.of(RuntimeException.class)));
        assertEquals(Outcome.ERROR, PgRace.classify(new SQLException("other", "23505"), List.of()));
        assertEquals(Outcome.ERROR, PgRace.classify(new AssertionError("operation assertion"), List.of()));
        assertEquals(Outcome.ERROR, PgRace.classify(new RuntimeException(new IllegalArgumentException()),
                List.of(IllegalArgumentException.class)));
    }

    @Test
    void handlesCyclicCauses() {
        var one = new Exception();
        var two = new Exception(one);
        one.initCause(two);
        assertEquals(Outcome.ERROR, PgRace.classify(one, List.of()));
    }

    @Test
    void validatesArgumentsBeforeUsingTheDataSource() {
        var race = PgRace.on(UNUSED);
        assertThrows(NullPointerException.class, () -> PgRace.on(null));
        assertThrows(IllegalArgumentException.class, () -> race.race(1, () -> {}));
        assertThrows(NullPointerException.class, () -> race.race(2, null));
        assertThrows(IllegalArgumentException.class, () -> race.trials(0));
        assertThrows(IllegalArgumentException.class, () -> race.trialTimeout(Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> race.trialTimeout(Duration.ofSeconds(-1)));
        assertThrows(IllegalArgumentException.class, () -> race.expectSuccesses(-1));
        assertThrows(IllegalArgumentException.class, () -> race.reset(" "));
        assertThrows(IllegalArgumentException.class, () -> race.invariant(" ", "SELECT true"));
        assertThrows(IllegalArgumentException.class, () -> race.invariant("rule", " "));
        assertThrows(NullPointerException.class, () -> race.rejectsWith(IllegalStateException.class, null));
        assertThrows(IllegalStateException.class, race::run);
        race.race(2, () -> {});
        assertThrows(IllegalStateException.class, race::run);
        race.expectSuccesses(3);
        assertThrows(IllegalStateException.class, race::run);
    }

    @Test
    void validatesDifferentOperations() {
        var race = PgRace.on(UNUSED);
        assertThrows(NullPointerException.class, () -> race.race(null, () -> {}));
        assertThrows(NullPointerException.class, () -> race.race(() -> {}, null));
        assertThrows(NullPointerException.class, () -> race.race(() -> {}, () -> {}, () -> {}, null));
        assertThrows(NullPointerException.class, () -> race.race(() -> {}, () -> {}, (ThrowingRunnable[]) null));
        race.race(() -> {}, () -> {}).expectSuccesses(3);
        assertThrows(IllegalStateException.class, race::run);
    }

    @Test
    void runsEachDifferentOperationOnceAtTheSameTime() {
        var allStarted = new CyclicBarrier(3);
        var calls = new ConcurrentLinkedQueue<String>();
        PgRace.on(UNUSED).race(meet("pay", calls, allStarted), meet("cancel", calls, allStarted),
                meet("refund", calls, allStarted)).expectSuccesses(3).trials(3).run().assertNoViolations();
        var all = List.copyOf(calls);
        assertEquals(9, all.size());
        for (int i = 0; i < 9; i += 3) {
            assertEquals(List.of("cancel", "pay", "refund"), all.subList(i, i + 3).stream().sorted().toList());
        }
    }

    private static ThrowingRunnable meet(String name, Queue<String> calls, CyclicBarrier allStarted) {
        return () -> {
            calls.add(name);
            allStarted.await(5, TimeUnit.SECONDS);
        };
    }

    @Test
    void differentOperationsAreClassifiedOneByOne() {
        var report = PgRace.on(UNUSED).race(() -> {}, () -> { throw new IllegalStateException("already paid"); })
                .rejectsWith(IllegalStateException.class).expectSuccesses(1).expectRejections(1).trials(3).run();
        report.assertNoViolations();
        assertEquals(3, report.trials().size());
        for (var trial : report.trials()) {
            assertEquals(1, trial.counts().get(Outcome.SUCCESS));
            assertEquals(1, trial.counts().get(Outcome.REJECTED));
        }
    }

    @Test
    void theLastRaceCallWins() {
        var first = new AtomicInteger();
        var second = new AtomicInteger();
        PgRace.on(UNUSED).race(first::incrementAndGet, first::incrementAndGet, first::incrementAndGet)
                .race(2, second::incrementAndGet).expectSuccesses(2).run().assertNoViolations();
        PgRace.on(UNUSED).race(5, first::incrementAndGet)
                .race(second::incrementAndGet, second::incrementAndGet).expectSuccesses(2).run().assertNoViolations();
        assertEquals(0, first.get());
        assertEquals(4, second.get());
    }

    @Test
    void plannedDelaysCoverBothDirectionsEvenlyAndNeverChange() {
        var max = Duration.ofMillis(100);
        var hit = new java.util.TreeSet<Long>();
        for (int trial = 1; trial <= 200; trial++) {
            long delay = PgRace.plannedDelay(trial, max);
            if (trial % 2 != 0) {
                assertEquals(0, delay);
            } else {
                assertTrue(delay != 0 && Math.abs(delay) <= max.toNanos());
                hit.add(Math.floorDiv(delay, max.toNanos() / 10)); // Twenty steps of 10 ms from -100 to 100.
            }
        }
        assertEquals(20, hit.size());
        assertEquals(23.6, PgRace.plannedDelay(2, max) / 1e6, 0.1);
        assertEquals(-52.8, PgRace.plannedDelay(4, max) / 1e6, 0.1);
        assertEquals(0, PgRace.plannedDelay(2, Duration.ZERO));
    }

    @Test
    void spreadStartsDelaysTheSecondWorkerAndThenTheFirst() {
        var waits = new ConcurrentLinkedQueue<String>();
        var race = PgRace.on(UNUSED).race(() -> {}, () -> {}).expectSuccesses(2).trials(4);
        race.waiter = nanos -> waits.add(Thread.currentThread().getName() + " " + nanos / 1_000_000 + " ms");
        race.run().assertNoViolations();
        assertTrue(waits.isEmpty());

        var report = race.spreadStarts(Duration.ofMillis(100)).run();
        report.assertNoViolations();
        assertEquals(List.of("pgrace-worker-2 23 ms", "pgrace-worker-1 52 ms"), List.copyOf(waits));
        assertTrue(report.toString().endsWith("\n  Planned start times: 2 trials together, 2 up to 100.0 ms apart."),
                report::toString);
    }
    @Test
    void failureShowsThePlannedDelayOfTheFirstFailingTrial() {
        var ok = Map.of(Outcome.SUCCESS, 1);
        var bad = Map.of(Outcome.SUCCESS, 2);
        var one = new TrialResult(1, ok, List.of(), 1, null);
        var two = new TrialResult(2, ok, List.of(), 1, null);
        var three = new TrialResult(3, ok, List.of(), 1, null);
        var max = Duration.ofMillis(100);
        assertTrue(new RaceReport(List.of(new TrialResult(1, bad, List.of(), 1, null)), 0, false, false, max).toString()
                .endsWith("\n\nPlanned start times: 1 trials together, 0 up to 100.0 ms apart. In trial 1, both workers started together."));
        assertTrue(new RaceReport(List.of(one, new TrialResult(2, bad, List.of(), 1, null)), 0, false, false, max)
                .toString().endsWith("In trial 2, worker 2 was planned to start 23.6 ms later."));
        assertTrue(new RaceReport(List.of(one, two, three, new TrialResult(4, bad, List.of(), 1, null)), 0, false, false,
                max).toString().endsWith("In trial 4, worker 1 was planned to start 52.8 ms later."));
    }

    @Test
    void validatesSpreadStarts() {
        assertThrows(NullPointerException.class, () -> PgRace.on(UNUSED).spreadStarts(null));
        assertThrows(IllegalArgumentException.class, () -> PgRace.on(UNUSED).spreadStarts(Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> PgRace.on(UNUSED).spreadStarts(Duration.ofNanos(999_999)));
        var delay = Duration.ofMillis(10);
        assertInvalid(PgRace.on(UNUSED).race(3, () -> {}).expectSuccesses(3).trials(2).spreadStarts(delay),
                "spreadStarts needs exactly two workers");
        assertInvalid(PgRace.on(UNUSED).race(2, () -> {}).expectSuccesses(2).spreadStarts(delay),
                "spreadStarts needs at least two trials");
        assertInvalid(PgRace.on(UNUSED).race(2, () -> {}).expectSuccesses(2).trials(2).spreadStarts(delay)
                .trialTimeout(delay), "The longest delay must be shorter than the trial timeout");
    }

    @Test
    void aWaitingWorkerDoesNotRunAfterAnInterrupt() throws InterruptedException {
        abortWhileTheSecondWorkerWaits(Duration.ofSeconds(30), true, "Trial 2 was interrupted");
    }

    @Test
    void aWaitingWorkerDoesNotRunAfterATimeout() throws InterruptedException {
        abortWhileTheSecondWorkerWaits(Duration.ofSeconds(1), false, "Trial 2 timed out");
    }

    private static void abortWhileTheSecondWorkerWaits(Duration timeout, boolean interrupt, String message)
            throws InterruptedException {
        var waiting = new AtomicReference<Thread>();
        var entered = new CountDownLatch(1);
        var aborted = new CountDownLatch(1);
        var secondCalls = new AtomicInteger();
        var failure = new AtomicReference<RaceAbortedError>();
        var race = PgRace.on(UNUSED).race(() -> {}, secondCalls::incrementAndGet).expectSuccesses(2).trials(2)
                .trialTimeout(timeout).spreadStarts(Duration.ofMillis(100));
        race.waiter = nanos -> {
            waiting.set(Thread.currentThread());
            entered.countDown();
            awaitIgnoringInterrupts(aborted); // As if it woke up just before the interrupt arrived.
        };
        var runner = PgRace.daemon("runner", () -> failure.set(assertThrows(RaceAbortedError.class, race::run)));
        runner.start();
        assertTrue(entered.await(20, TimeUnit.SECONDS));
        if (interrupt) {
            runner.interrupt();
        }
        runner.join(20_000);
        aborted.countDown();
        waiting.get().join(20_000);
        assertFalse(waiting.get().isAlive());
        assertEquals(1, secondCalls.get());
        assertTrue(failure.get().getMessage().startsWith(message), failure.get()::getMessage);
        assertEquals(1, failure.get().partialReport().trials().size());
    }
    @Test
    void successSummaryDoesNotClaimProof() {
        var allStarted = new CountDownLatch(3);
        var report = PgRace.on(UNUSED).race(3, () -> {
            assertTrue(Thread.currentThread().isDaemon());
            assertTrue(Thread.currentThread().getName().startsWith("pgrace-worker-"));
            allStarted.countDown();
            assertTrue(allStarted.await(5, TimeUnit.SECONDS));
        }).expectSuccesses(3).trials(2).run();
        assertEquals("""
                No violation seen in 2 trials. This is not proof that none can happen.
                  Totals: 6 successful, 0 rejected, 0 DB conflicts.
                  Pool capacity: not checked. A pool smaller than the worker count can hide a race.""",
                report.toString());
        assertEquals(TrialStatus.OK, report.trials().get(0).status());
        assertEquals(0, report.errorTrials());
        assertTrue(report.firstFailingTrial().isEmpty());
        report.assertNoViolations();
    }

    @Test
    void failureSummaryIncludesFirstFailingTrialAndCounts() {
        var attempted = new AtomicInteger();
        var report = PgRace.on(UNUSED).race(2, () -> {
            if (attempted.getAndIncrement() >= 2) {
                throw new IllegalStateException("sold out");
            }
        }).rejectsWith(IllegalStateException.class).expectSuccesses(2).trials(3).run();
        assertEquals(2, report.violatedTrials());
        assertEquals(0, report.errorTrials());
        var first = report.firstFailingTrial().orElseThrow();
        assertEquals(TrialStatus.VIOLATED, first.status());
        assertEquals(2, first.number());
        assertEquals(2, first.counts().get(Outcome.REJECTED));
        assertEquals(0, first.counts().get(Outcome.ERROR));
        assertEquals(2, first.expectedSuccesses());
        assertFailureText(report, """
                VIOLATED in 2 of 3 trials. Error trials: 0.

                First failing trial: 2
                  Successful: 0 (expected 2)
                  Rejected: 2
                  DB conflicts: 0
                  Errors: 0

                Hint: No reset is set. If the trials share data, restore it with reset(...).""");
    }

    @Test
    void resetHintNeedsALaterViolatedTrialAndNoReset() {
        var counts = Map.of(Outcome.SUCCESS, 2);
        var first = new TrialResult(1, counts, List.of(), 1, null);
        var second = new TrialResult(2, counts, List.of(), 1, null);
        assertTrue(new RaceReport(List.of(second), 0, true, false, Duration.ZERO).toString().endsWith(Hints.RESET));
        assertFalse(new RaceReport(List.of(second), 0, false, false, Duration.ZERO).toString().contains("Hint:"));
        assertFalse(new RaceReport(List.of(first, second), 0, true, false, Duration.ZERO).toString().contains("Hint:"));
    }

    @Test
    void undeclaredExceptionIsStillAnErrorAndMentionsRejectsWith() {
        var report = PgRace.on(UNUSED).race(2, () -> { throw new IllegalStateException("sold out"); })
                .expectSuccesses(1).run();
        assertFailureText(report, """
                ERROR in 1 of 1 trials. Violated trials: 0.

                First failing trial: 1
                  Successful: 0 (expected 1)
                  Rejected: 0
                  DB conflicts: 0
                  Errors: 2

                  First operation error: java.lang.IllegalStateException: sold out

                Hint: If this is an expected business refusal, declare it with rejectsWith(...). \
                If a framework wrapped it, unwrap only that refusal first.""");
    }

    @Test
    void errorsAndDatabaseFailuresAreNotPossibleRefusals() {
        var cyclic = new Exception();
        cyclic.initCause(new Exception(cyclic));
        assertTrue(Hints.maybeRefusal(cyclic));
        assertFalse(Hints.maybeRefusal(null));
        assertFalse(Hints.maybeRefusal(new AssertionError("broken")));
        assertFalse(Hints.maybeRefusal(new RuntimeException(new SQLException("duplicate key", "23505"))));
    }

    @Test
    void springHintIsOnlyForOperationErrors() {
        var failed = new TrialResult(1, Map.of(Outcome.ERROR, 1), List.of(), null, new AssertionError("broken"));
        var violated = new TrialResult(1, Map.of(Outcome.SUCCESS, 2), List.of(), 1, null);
        assertTrue(new RaceReport(List.of(failed), 0, false, true, Duration.ZERO).toString().endsWith(Hints.SPRING_TRANSACTION));
        assertFalse(new RaceReport(List.of(violated), 0, false, true, Duration.ZERO).toString().contains("Hint:"));
        assertFalse(Hints.springTransactionOpen(), "Spring is not on this classpath");
    }

    @Test
    void poolHintNeedsAPoolThatRanOut() {
        assertTrue(poolCheckFailure(1, new SQLTransientConnectionException("timed out")).endsWith(Hints.SMALL_POOL));
        assertFalse(poolCheckFailure(0, new SQLTransientConnectionException("database is down")).contains("Hint:"));
        assertFalse(poolCheckFailure(1, new SQLException("too many clients", "53300")).contains("Hint:"));
    }

    @Test
    void poolHintIsNotGivenWhenTheQueryIsTheProblem() {
        var pool = new FakePool(3);
        var never = new CountDownLatch(1);
        pool.onQuery = session -> {
            if (session == 2) {
                never.await();
            }
        };
        assertFalse(poolCheckFailure(pool.source).contains("Hint:"), "The second query hangs");
        pool.onQuery = session -> {
            if (session == 4) {
                throw new SQLTransientConnectionException("connection lost");
            }
        };
        assertFalse(poolCheckFailure(pool.source).contains("Hint:"), "The second query fails");
    }

    @Test
    void poolHintIsGivenWhenABorrowHangs() {
        var pool = new FakePool(3);
        var borrows = new AtomicInteger();
        var source = proxy(DataSource.class, (p, method, args) -> {
            if (borrows.incrementAndGet() == 2) {
                new CountDownLatch(1).await();
            }
            return pool.source.getConnection();
        });
        assertTrue(poolCheckFailure(source).endsWith(Hints.SMALL_POOL));
    }

    @Test
    void abortKeepsTheHintsOfItsPartialReport() {
        var calls = new AtomicInteger();
        var failure = assertThrows(RaceAbortedError.class, () -> PgRace.on(UNUSED).race(2, () -> {
            if (calls.getAndIncrement() < 2) {
                throw new IllegalStateException("sold out");
            }
            Thread.sleep(60_000);
        }).expectSuccesses(1).trials(2).trialTimeout(Duration.ofSeconds(1)).run());
        assertInstanceOf(TimeoutException.class, failure.getCause());
        assertTrue(failure.partialReport().toString().endsWith(Hints.REJECTION));
        assertEquals("Trial 2 timed out after PT1S. Work may still be running; run aborted after 1 of 2 trials completed."
                + "\n\nPartial report:\n" + failure.partialReport(), failure.getMessage());
    }

    private static String poolCheckFailure(DataSource source) {
        return assertThrows(RaceAbortedError.class, () -> PgRace.on(source).race(3, () -> {}).expectSuccesses(3)
                .checkPoolCapacity().trialTimeout(Duration.ofMillis(500)).run()).getMessage();
    }

    private static String poolCheckFailure(int available, SQLException afterwards) {
        var pool = new FakePool(3);
        var borrows = new AtomicInteger();
        var source = proxy(DataSource.class, (p, method, args) -> {
            if (borrows.getAndIncrement() >= available) {
                throw afterwards;
            }
            return pool.source.getConnection();
        });
        return poolCheckFailure(source);
    }

    @Test
    void distinguishesFailedInvariantsFromInvariantErrors() {
        var counts = Map.of(Outcome.SUCCESS, 2, Outcome.ERROR, 0);
        var failed = new InvariantResult("stock is zero", InvariantStatus.FAIL, "");
        var malformed = new InvariantResult("reservation count", InvariantStatus.ERROR, "SQL returned null");
        var violation = new TrialResult(2, counts, List.of(failed), 2, null);
        var error = new TrialResult(1, counts, List.of(failed, malformed), 1, null);
        var report = new RaceReport(List.of(error, violation), 0);
        assertEquals(TrialStatus.VIOLATED, violation.status());
        assertEquals(TrialStatus.ERROR, error.status());
        assertFalse(error.violated());
        assertEquals(1, report.violatedTrials());
        assertEquals(1, report.errorTrials());
        assertSame(error, report.firstFailingTrial().orElseThrow());
        assertFailureText(report, """
                VIOLATED in 1 of 2 trials. Error trials: 1.
                Error trials that also failed a check: 1.

                First failing trial: 1
                  Successful: 2 (expected 1)
                  Rejected: 0
                  DB conflicts: 0
                  Errors: 0

                  FAIL  stock is zero
                  ERROR  reservation count: SQL returned null""");
    }

    @Test
    void failureSummaryOmitsExpectationWhenNoneWasSet() {
        var counts = Map.of(Outcome.SUCCESS, 1, Outcome.DB_CONFLICT, 1, Outcome.ERROR, 0);
        var invariants = List.of(new InvariantResult("stock is zero", InvariantStatus.PASS, ""),
                new InvariantResult("one reservation", InvariantStatus.FAIL, ""));
        var report = new RaceReport(List.of(new TrialResult(1, counts, invariants, null, null)), 0);
        assertFailureText(report, """
                VIOLATED in 1 of 1 trials. Error trials: 0.

                First failing trial: 1
                  Successful: 1
                  Rejected: 0
                  DB conflicts: 1
                  Errors: 0

                  PASS  stock is zero
                  FAIL  one reservation""");
    }

    @Test
    void operationErrorRetainsOriginalThrowableAndCauseChain() {
        var root = new SQLException("database unavailable", "08001");
        var middle = new IllegalStateException("reservation failed", root);
        var failure = new RuntimeException("wrapped by service", middle);
        root.initCause(failure);
        var report = PgRace.on(UNUSED).race(2, () -> { throw failure; }).expectSuccesses(2).run();
        assertEquals(0, report.violatedTrials());
        assertEquals(1, report.errorTrials());
        var trial = report.firstFailingTrial().orElseThrow();
        assertEquals(TrialStatus.ERROR, trial.status());
        assertEquals(2, trial.counts().get(Outcome.ERROR));
        assertSame(failure, trial.firstOperationFailure());
        var evidence = trial.firstOperationError();
        assertEquals(failure + "; caused by " + middle + "; caused by " + root + "; caused by [cycle]", evidence);
        assertFailureText(report, """
                ERROR in 1 of 1 trials. Violated trials: 0.

                First failing trial: 1
                  Successful: 0 (expected 2)
                  Rejected: 0
                  DB conflicts: 0
                  Errors: 2

                  First operation error: java.lang.RuntimeException: wrapped by service
                    Caused by: java.lang.IllegalStateException: reservation failed
                    Caused by: java.sql.SQLException: database unavailable
                    Caused by: [cycle]""");
    }

    @Test
    void timeoutKeepsCompletedTrialsWithoutResettingWhileWorkersAreStillRunning() throws InterruptedException {
        var resets = new AtomicInteger();
        var statement = proxy(Statement.class, (p, method, args) -> switch (method.getName()) {
            case "execute" -> { resets.incrementAndGet(); yield false; }
            case "close" -> null;
            default -> throw new AssertionError(method.getName());
        });
        var connection = proxy(Connection.class, (p, method, args) -> switch (method.getName()) {
            case "setAutoCommit", "commit", "close" -> null;
            case "createStatement" -> statement;
            default -> throw new AssertionError(method.getName());
        });
        var source = proxy(DataSource.class, (p, method, args) -> connection);
        var started = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        var stopped = new CountDownLatch(2);
        try {
            var failure = assertThrows(RaceAbortedError.class, () -> PgRace.on(source).reset("reset")
                    .race(2, () -> {
                        if (resets.get() == 1) {
                            return;
                        }
                        started.countDown();
                        try {
                            while (true) {
                                try {
                                    release.await();
                                    break;
                                } catch (InterruptedException ignored) {
                                    // Model an operation that does not honor cancellation.
                                }
                            }
                        } finally {
                            stopped.countDown();
                        }
                    })
                    .expectSuccesses(1).trials(3).trialTimeout(Duration.ofSeconds(1)).run());
            var partial = failure.partialReport();
            assertEquals("""
                    Trial 2 timed out after PT1S. Work may still be running; run aborted after 1 of 3 trials completed.

                    Partial report:
                    VIOLATED in 1 of 1 trials. Error trials: 0.

                    First failing trial: 1
                      Successful: 2 (expected 1)
                      Rejected: 0
                      DB conflicts: 0
                      Errors: 0""", failure.getMessage());
            assertEquals(1, partial.trials().size());
            assertEquals(TrialStatus.VIOLATED, partial.trials().get(0).status());
            assertEquals(2, partial.trials().get(0).counts().get(Outcome.SUCCESS));
            assertEquals(0, started.getCount());
            assertEquals(2, stopped.getCount());
            assertEquals(2, resets.get());
        } finally {
            release.countDown();
            assertTrue(stopped.await(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void missingOutcomesCountAsZero() {
        var trial = new TrialResult(1, Map.of(), List.of(), null, null);
        assertEquals(TrialStatus.OK, trial.status());
        assertEquals(4, trial.counts().size());
        assertEquals(0, trial.counts().get(Outcome.ERROR));
    }

    @Test
    void passSummaryShowsWhenNothingSucceeded() {
        var report = PgRace.on(UNUSED).race(2, () -> { throw new SQLException("conflict", "40001"); })
                .expectRejections(0).trials(3).run();
        report.assertNoViolations();
        assertEquals("""
                No violation seen in 3 trials. This is not proof that none can happen.
                  Totals: 0 successful, 0 rejected, 6 DB conflicts.
                  Trials where no operation succeeded: 3.
                  Pool capacity: not checked. A pool smaller than the worker count can hide a race.""",
                report.toString());
    }

    @Test
    void expectedOutcomesCatchConflictsThatReplaceRejections() {
        var calls = new AtomicInteger();
        var report = PgRace.on(UNUSED).race(3, () -> {
            if (calls.getAndIncrement() > 0) {
                throw new SQLException("conflict", "40001");
            }
        }).rejectsWith(IllegalStateException.class).expectSuccesses(1).expectRejections(2).expectDbConflicts(0).run();
        assertFailureText(report, """
                VIOLATED in 1 of 1 trials. Error trials: 0.

                First failing trial: 1
                  Successful: 1 (expected 1)
                  Rejected: 0
                  DB conflicts: 2
                  Errors: 0

                  FAIL  exactly 2 rejected
                  FAIL  exactly 0 DB conflicts""");
    }

    @Test
    void minimumSuccessesAcceptsMoreButNotFewer() {
        PgRace.on(UNUSED).race(3, () -> {}).expectAtLeastSuccesses(2).run().assertNoViolations();
        var report = PgRace.on(UNUSED).race(3, () -> { throw new IllegalStateException("sold out"); })
                .rejectsWith(IllegalStateException.class).expectAtLeastSuccesses(1).run();
        assertEquals(1, report.violatedTrials());
        assertTrue(report.toString().contains("FAIL  at least 1 successful"));
    }

    @Test
    void expectedOutcomesAreNotCheckedWhenAnOperationErrored() {
        var report = PgRace.on(UNUSED).race(2, () -> { throw new IllegalStateException("broken"); })
                .rejectsWith(IllegalArgumentException.class).expectRejections(2).run();
        assertEquals(1, report.errorTrials());
        assertTrue(report.trials().get(0).invariants().isEmpty());
    }

    @Test
    void validatesExpectedOutcomes() {
        var race = PgRace.on(UNUSED).race(2, () -> {});
        assertThrows(IllegalArgumentException.class, () -> race.expectAtLeastSuccesses(0));
        assertThrows(IllegalArgumentException.class, () -> race.expectRejections(-1));
        assertThrows(IllegalArgumentException.class, () -> race.expectDbConflicts(-1));
        race.expectSuccesses(1).expectRejections(1);
        assertInvalid(race, "Declare the expected rejection types with rejectsWith");
        race.rejectsWith(IllegalStateException.class).expectRejections(2);
        assertInvalid(race, "Expected outcomes cannot exceed the worker count");
        race.expectRejections(0).expectDbConflicts(0);
        assertInvalid(race, "Expected successes, rejections and conflicts must add up to the worker count");
        var noRejections = PgRace.on(UNUSED).race(2, () -> {}).expectSuccesses(1).expectDbConflicts(0);
        assertInvalid(noRejections, "Expected successes, rejections and conflicts must add up to the worker count");
        race.expectAtLeastSuccesses(1);
        assertInvalid(race, "Use either expectSuccesses or expectAtLeastSuccesses, not both");
    }

    @Test
    void poolCheckHoldsOneConnectionPerWorkerAndReturnsThem() {
        var pool = new FakePool(3);
        var report = PgRace.on(pool.source).race(3, () -> {}).expectSuccesses(3).checkPoolCapacity().run();
        assertEquals(3, pool.peak.get());
        assertEquals(0, pool.open.get());
        assertTrue(report.toString().endsWith("Pool capacity: 3 connections held at once before the first trial."));
    }

    @Test
    void poolCheckCountsDifferentOperations() {
        var pool = new FakePool(3);
        PgRace.on(pool.source).race(() -> {}, () -> {}, () -> {}).expectSuccesses(3).checkPoolCapacity().run();
        assertEquals(3, pool.peak.get());
    }

    @Test
    void poolCheckAbortsBeforeAnyOperationWhenThePoolIsTooSmall() {
        var pool = new FakePool(2);
        var calls = new AtomicInteger();
        var failure = assertThrows(RaceAbortedError.class, () -> PgRace.on(pool.source)
                .race(3, calls::incrementAndGet).expectSuccesses(3).checkPoolCapacity().run());
        assertEquals("""
                Pool capacity check failed: got 2 of 3 connections at once (java.sql.SQLException: pool exhausted). \
                A pool smaller than the worker count can hide a race; run aborted after 0 of 1 trials completed.

                Partial report:
                No trials completed.""", failure.getMessage());
        assertEquals(0, calls.get());
        assertEquals(0, pool.open.get());
    }

    @Test
    void poolCheckIsBoundedByTheTrialTimeout() {
        var source = proxy(DataSource.class, (p, method, args) -> {
            new CountDownLatch(1).await();
            return null;
        });
        var failure = assertThrows(RaceAbortedError.class, () -> PgRace.on(source).race(2, () -> {})
                .expectSuccesses(2).checkPoolCapacity().trialTimeout(Duration.ofMillis(200)).run());
        assertTrue(failure.getMessage().startsWith(
                "Pool capacity check failed: got 0 of 2 connections at once (timed out after PT0.2S)"));
    }

    @Test
    void poolCheckReturnsHeldConnectionsAndStopsBorrowingWhenAbandoned() throws InterruptedException {
        var pool = new FakePool(3);
        var borrows = new AtomicInteger();
        var secondBorrow = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var checker = new AtomicReference<Thread>();
        var source = proxy(DataSource.class, (p, method, args) -> {
            if (borrows.incrementAndGet() == 2) {
                checker.set(Thread.currentThread());
                secondBorrow.countDown();
                awaitIgnoringInterrupts(release); // Also clears the interrupt, like some pools do.
            }
            return pool.source.getConnection();
        });
        try {
            var failure = interruptPoolCheck(source, secondBorrow);
            assertTrue(failure.getMessage().contains("got 1 of 3 connections at once (interrupted)"));
            assertEquals(0, pool.open.get(), "The first connection must be returned while the second is still blocked");
        } finally {
            release.countDown();
        }
        checker.get().join(10_000);
        assertFalse(checker.get().isAlive());
        assertEquals(0, pool.open.get());
        assertEquals(2, borrows.get(), "No further borrow after the abort");
        assertEquals(1, pool.queries.get(), "A late connection is closed without using it");
    }

    @Test
    void poolCheckDoesNotWaitForAConnectionThatBlocksWhileBeingReturned() throws InterruptedException {
        var pool = new FakePool(3);
        var borrows = new AtomicInteger();
        var secondBorrow = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        pool.onClose = () -> awaitIgnoringInterrupts(release);
        var source = proxy(DataSource.class, (p, method, args) -> {
            if (borrows.incrementAndGet() == 2) {
                secondBorrow.countDown();
                awaitIgnoringInterrupts(release);
            }
            return pool.source.getConnection();
        });
        try {
            var failure = interruptPoolCheck(source, secondBorrow);
            assertEquals("Connections are still being returned", failure.getCause().getSuppressed()[0].getMessage());
        } finally {
            release.countDown();
        }
    }

    /** Interrupts a run once its second borrow is blocked. Fails if the run does not end while it stays blocked. */
    private static RaceAbortedError interruptPoolCheck(DataSource source, CountDownLatch secondBorrow)
            throws InterruptedException {
        var failure = new AtomicReference<Throwable>();
        var caller = PgRace.daemon("caller", () -> {
            try {
                PgRace.on(source).race(3, () -> {}).expectSuccesses(3).checkPoolCapacity()
                        .trialTimeout(Duration.ofMinutes(5)).run();
            } catch (Throwable problem) {
                failure.set(problem);
            }
        });
        caller.start();
        assertTrue(secondBorrow.await(10, TimeUnit.SECONDS));
        caller.interrupt();
        caller.join(10_000);
        assertFalse(caller.isAlive(), "The caller is stuck");
        return assertInstanceOf(RaceAbortedError.class, failure.get());
    }

    private static void awaitIgnoringInterrupts(CountDownLatch latch) {
        while (true) {
            try {
                latch.await();
                return;
            } catch (InterruptedException ignored) {
                // Model a JDBC call that does not honor interruption.
            }
        }
    }

    @Test
    void poolCheckRejectsARepeatedConnectionAndReturnsItOnce() throws Exception {
        var pool = new FakePool(1);
        var same = pool.source.getConnection();
        var failure = assertThrows(RaceAbortedError.class, () -> PgRace.on(proxy(DataSource.class, (p, m, a) -> same))
                .race(2, () -> {}).expectSuccesses(2).checkPoolCapacity().run());
        assertTrue(failure.getMessage().contains("two connections share one PostgreSQL session"));
        assertFalse(failure.getMessage().contains("Hint:"));
        assertEquals(0, pool.open.get());
    }

    @Test
    void poolCheckCleansUpAConnectionWhoseQueryFailed() {
        var calls = new ArrayList<String>();
        var queryFailure = new SQLException("query failed");
        var rollbackFailure = new IllegalStateException("rollback failed");
        var failure = assertThrows(RaceAbortedError.class,
                () -> PgRace.on(failingSource(calls, true, queryFailure, rollbackFailure)).race(2, () -> {})
                        .expectSuccesses(2).checkPoolCapacity().run());
        assertSame(queryFailure, failure.getCause());
        assertSame(rollbackFailure, queryFailure.getSuppressed()[0]);
        assertEquals(List.of("setAutoCommit false", "SELECT pg_backend_pid()", "rollback", "close"), calls);
    }

    @Test
    void poolCheckAbortsWhenAConnectionCannotBeReturnedAndStillReturnsTheOthers() {
        var pool = new FakePool(3);
        var calls = new AtomicInteger();
        pool.onClose = () -> {
            if (pool.open.get() == 2) {
                throw new IllegalStateException("close failed");
            }
        };
        var failure = assertThrows(RaceAbortedError.class, () -> PgRace.on(pool.source)
                .race(3, calls::incrementAndGet).expectSuccesses(3).checkPoolCapacity().run());
        assertTrue(failure.getMessage().startsWith("Pool capacity check failed: got 3 of 3 connections at once "
                + "(java.lang.IllegalStateException: close failed); run aborted"), failure::getMessage);
        assertEquals(0, calls.get());
        assertEquals(0, pool.open.get());
    }

    @Test
    void invariantRestoresAutoCommitAfterRollback() {
        for (boolean autoCommit : new boolean[] { true, false }) {
            var calls = new ArrayList<String>();
            var source = failingSource(calls, autoCommit, new SQLException("query failed"), null);
            var report = PgRace.on(source).race(2, () -> {}).invariant("rule", "query").run();
            assertEquals(InvariantStatus.ERROR, report.trials().get(0).invariants().get(0).status());
            assertEquals(List.of("setAutoCommit false", "SET TRANSACTION READ ONLY", "query", "rollback",
                    "setAutoCommit " + autoCommit, "close"), calls);
        }
    }

    @Test
    void invariantReportsBothQueryAndCleanupFailures() {
        var source = failingSource(new ArrayList<>(), true, new SQLException("query failed"),
                new SQLException("rollback failed"));
        var report = PgRace.on(source).race(2, () -> {}).invariant("rule", "query").run();
        assertEquals("java.sql.SQLException: query failed; cleanup also failed: java.sql.SQLException: rollback failed",
                report.trials().get(0).invariants().get(0).detail());
    }

    @Test
    void uncheckedInvariantFailureStillCleansUpAndStaysPrimary() {
        var calls = new ArrayList<String>();
        var queryFailure = new IllegalStateException("query failed");
        var rollbackFailure = new IllegalStateException("rollback failed");
        var failure = assertThrows(RaceAbortedError.class,
                () -> PgRace.on(failingSource(calls, true, queryFailure, rollbackFailure)).race(2, () -> {})
                        .invariant("rule", "query").run());
        assertSame(queryFailure, failure.getCause());
        assertSame(rollbackFailure, queryFailure.getSuppressed()[0]);
        assertEquals(List.of("setAutoCommit false", "SET TRANSACTION READ ONLY", "query", "rollback", "close"), calls);
    }

    private static DataSource failingSource(List<String> calls, boolean autoCommit, Exception queryFailure,
                                            Exception rollbackFailure) {
        var statement = proxy(Statement.class, (p, method, args) -> {
            if (method.getName().equals("close")) {
                return null;
            }
            calls.add((String) args[0]);
            if (method.getName().equals("executeQuery")) {
                throw queryFailure;
            }
            return false;
        });
        var connection = proxy(Connection.class, (p, method, args) -> {
            switch (method.getName()) {
                case "getAutoCommit" -> { return autoCommit; }
                case "createStatement" -> { return statement; }
                case "setAutoCommit" -> calls.add("setAutoCommit " + args[0]);
                case "close" -> calls.add("close");
                case "rollback" -> {
                    calls.add("rollback");
                    if (rollbackFailure != null) {
                        throw rollbackFailure;
                    }
                }
                default -> throw new AssertionError(method.getName());
            }
            return null;
        });
        return proxy(DataSource.class, (p, method, args) -> connection);
    }

    private static void assertInvalid(PgRace race, String message) {
        assertEquals(message, assertThrows(IllegalStateException.class, race::run).getMessage());
    }

    private interface SessionStep {
        void run(int session) throws Exception;
    }

    private static final class FakePool {
        final AtomicInteger open = new AtomicInteger();
        final AtomicInteger peak = new AtomicInteger();
        final AtomicInteger sessions = new AtomicInteger();
        final AtomicInteger queries = new AtomicInteger();
        final DataSource source;
        volatile Runnable onClose = () -> {};
        volatile SessionStep onQuery = session -> {};

        FakePool(int size) {
            source = proxy(DataSource.class, (p, method, args) -> {
                if (open.get() == size) {
                    throw new SQLException("pool exhausted");
                }
                peak.accumulateAndGet(open.incrementAndGet(), Math::max);
                int session = sessions.incrementAndGet();
                var rows = proxy(ResultSet.class, (r, call, values) -> switch (call.getName()) {
                    case "next" -> true;
                    case "getInt" -> session;
                    case "close" -> null;
                    default -> throw new AssertionError(call.getName());
                });
                var statement = proxy(Statement.class, (s, call, values) -> switch (call.getName()) {
                    case "executeQuery" -> {
                        queries.incrementAndGet();
                        onQuery.run(session);
                        yield rows;
                    }
                    case "close" -> null;
                    default -> throw new AssertionError(call.getName());
                });
                return proxy(Connection.class, (c, call, values) -> switch (call.getName()) {
                    case "getAutoCommit" -> true;
                    case "setAutoCommit", "rollback" -> null;
                    case "createStatement" -> statement;
                    case "close" -> {
                        open.decrementAndGet();
                        onClose.run();
                        yield null;
                    }
                    default -> throw new AssertionError(call.getName());
                });
            });
        }
    }

    @Test
    void acceptsTrueAndFalseAsDistinctResults() throws SQLException {
        assertEquals(InvariantStatus.PASS, status(1, "bool", true));
        assertEquals(InvariantStatus.FAIL, status(1, "bool", false));
    }

    @Test
    void rejectsNoRow() throws SQLException {
        assertEquals(InvariantStatus.ERROR, status(1, "bool"));
    }

    @Test
    void rejectsNull() throws SQLException {
        assertEquals(InvariantStatus.ERROR, status(1, "bool", (Object) null));
    }

    @Test
    void rejectsTwoRows() throws SQLException {
        assertEquals(InvariantStatus.ERROR, status(1, "bool", true, true));
    }

    @Test
    void rejectsNonBooleanAndExtraColumns() throws SQLException {
        assertEquals(InvariantStatus.ERROR, status(1, "text", "true"));
        assertEquals(InvariantStatus.ERROR, status(1, "bit", true));
        assertEquals(InvariantStatus.ERROR, status(2, "bool", true));
    }

    private static void assertFailureText(RaceReport report, String expected) {
        assertEquals(expected, report.toString());
        assertEquals(expected, assertThrows(AssertionError.class, report::assertNoViolations).getMessage());
    }

    private static InvariantStatus status(int columns, String type, Object... values) throws SQLException {
        var metadata = proxy(ResultSetMetaData.class, (p, method, args) -> switch (method.getName()) {
            case "getColumnCount" -> columns;
            case "getColumnTypeName" -> type;
            default -> throw new AssertionError(method.getName());
        });
        var index = new AtomicInteger(-1);
        var rows = proxy(ResultSet.class, (p, method, args) -> switch (method.getName()) {
            case "getMetaData" -> metadata;
            case "next" -> index.incrementAndGet() < values.length;
            case "getObject" -> values[index.get()];
            default -> throw new AssertionError(method.getName());
        });
        return PgRace.readInvariant("rule", rows).status();
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, handler));
    }
}
