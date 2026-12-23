package io.github.mostavassoli.pgrace;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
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
    void successSummaryDoesNotClaimProof() {
        var allStarted = new CountDownLatch(3);
        var report = PgRace.on(UNUSED).race(3, () -> {
            assertFalse(Thread.currentThread().isVirtual());
            allStarted.countDown();
            assertTrue(allStarted.await(5, TimeUnit.SECONDS));
        }).expectSuccesses(3).trials(2).run();
        assertEquals("""
                No violation seen in 2 trials. This is not proof that none can happen.
                  Totals: 6 successful, 0 rejected, 0 DB conflicts.
                  Pool capacity: not checked. A pool smaller than the worker count can hide a race.""",
                report.toString());
        assertEquals(TrialStatus.OK, report.trials().getFirst().status());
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
                  Errors: 0""");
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
                Error trials that also failed an invariant: 1.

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
            assertEquals(TrialStatus.VIOLATED, partial.trials().getFirst().status());
            assertEquals(2, partial.trials().getFirst().counts().get(Outcome.SUCCESS));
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
        }).expectSuccesses(1).expectRejections(2).expectDbConflicts(0).run();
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
                .expectRejections(2).run();
        assertEquals(1, report.errorTrials());
        assertTrue(report.trials().getFirst().invariants().isEmpty());
    }

    @Test
    void validatesExpectedOutcomes() {
        var race = PgRace.on(UNUSED).race(2, () -> {});
        assertThrows(IllegalArgumentException.class, () -> race.expectAtLeastSuccesses(0));
        assertThrows(IllegalArgumentException.class, () -> race.expectRejections(-1));
        assertThrows(IllegalArgumentException.class, () -> race.expectDbConflicts(-1));
        race.expectSuccesses(1).expectRejections(2);
        assertThrows(IllegalStateException.class, race::run);
        race.expectRejections(1).expectAtLeastSuccesses(1);
        assertThrows(IllegalStateException.class, race::run);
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

    private static final class FakePool {
        final AtomicInteger open = new AtomicInteger();
        final AtomicInteger peak = new AtomicInteger();
        final DataSource source;

        FakePool(int size) {
            source = proxy(DataSource.class, (p, method, args) -> {
                if (open.get() == size) {
                    throw new SQLException("pool exhausted");
                }
                peak.accumulateAndGet(open.incrementAndGet(), Math::max);
                return proxy(Connection.class, (c, call, values) -> {
                    assertEquals("close", call.getName());
                    open.decrementAndGet();
                    return null;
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
