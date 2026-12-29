package io.github.mostavassoli.pgrace;

import java.time.Duration;
import java.util.Collections;
import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/** Evidence from completed race trials. */
public final class RaceReport {
    /** The result of one operation. */
    public enum Outcome {
        /** The operation returned normally. */
        SUCCESS,
        /** The operation threw a declared business rejection. */
        REJECTED,
        /** The operation hit a database deadlock or serialization failure. */
        DB_CONFLICT,
        /** The operation failed unexpectedly. */
        ERROR
    }

    /** The result of one invariant query or expected outcome count. */
    public enum InvariantStatus {
        /** The query returned true, or the count matched. */
        PASS,
        /** The query returned false, or the count did not match. */
        FAIL,
        /** The query failed or did not return the required boolean result. */
        ERROR
    }

    /** The overall result of one trial. Errors take precedence over violations. */
    public enum TrialStatus {
        /** The trial had no violations or errors. */
        OK,
        /** The trial violated a rule without any errors. */
        VIOLATED,
        /** An operation or invariant evaluation errored. */
        ERROR
    }

    /**
     * The evidence for one invariant or expected outcome count.
     * @param name the invariant label
     * @param status the result of the query
     * @param detail an explanation when the invariant could not be evaluated, otherwise empty
     */
    public record InvariantResult(String name, InvariantStatus status, String detail) {}

    /**
     * The evidence for one completed trial.
     * @param number the trial number, starting at one
     * @param counts the operation counts by outcome; a missing outcome counts as zero
     * @param invariants results of expected outcome counts, if any, then invariants in declaration order
     * @param expectedSuccesses the expected count, or {@code null} if none was specified
     * @param firstOperationFailure the first unexpected operation failure, or {@code null}
     */
    public record TrialResult(int number, Map<Outcome, Integer> counts,
                              List<InvariantResult> invariants, Integer expectedSuccesses,
                              Throwable firstOperationFailure) {
        /** Creates a trial result with copies of its counts and invariant results. */
        public TrialResult {
            var complete = new EnumMap<Outcome, Integer>(Outcome.class);
            for (var outcome : Outcome.values()) {
                complete.put(outcome, counts.getOrDefault(outcome, 0));
            }
            counts = Collections.unmodifiableMap(complete);
            invariants = List.copyOf(invariants);
        }

        /** {@return whether the trial violated a rule without any errors} */
        public boolean violated() {
            return status() == TrialStatus.VIOLATED;
        }

        /** {@return the overall status of the trial} */
        public TrialStatus status() {
            if (counts.get(Outcome.ERROR) != 0) {
                return TrialStatus.ERROR;
            }
            boolean violation = expectedSuccesses != null && !expectedSuccesses.equals(counts.get(Outcome.SUCCESS));
            for (var invariant : invariants) {
                if (invariant.status() == InvariantStatus.ERROR) {
                    return TrialStatus.ERROR;
                }
                violation |= invariant.status() == InvariantStatus.FAIL;
            }
            return violation ? TrialStatus.VIOLATED : TrialStatus.OK;
        }

        /** {@return the first operation error and its cause chain, or {@code null} if none occurred} */
        public String firstOperationError() {
            return describeOperationError("; caused by ");
        }

        private String describeOperationError(String causePrefix) {
            if (firstOperationFailure == null) {
                return null;
            }
            var detail = new StringBuilder(firstOperationFailure.toString());
            var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
            seen.add(firstOperationFailure);
            for (var cause = firstOperationFailure.getCause(); cause != null; cause = cause.getCause()) {
                detail.append(causePrefix);
                if (!seen.add(cause)) {
                    detail.append("[cycle]");
                    break;
                }
                detail.append(cause);
            }
            return detail.toString();
        }

        @Override
        public String toString() {
            return "Trial " + number + " (" + status() + ")" + describeDetails();
        }

        private String describeDetails() {
            var detail = new StringBuilder("\n  Successful: ").append(counts.getOrDefault(Outcome.SUCCESS, 0));
            if (expectedSuccesses != null) {
                detail.append(" (expected ").append(expectedSuccesses).append(')');
            }
            detail.append("\n  Rejected: ").append(counts.getOrDefault(Outcome.REJECTED, 0))
                    .append("\n  DB conflicts: ").append(counts.getOrDefault(Outcome.DB_CONFLICT, 0))
                    .append("\n  Errors: ").append(counts.getOrDefault(Outcome.ERROR, 0));
            if (!invariants.isEmpty()) {
                detail.append('\n');
                for (var invariant : invariants) {
                    detail.append("\n  ").append(invariant.status()).append("  ").append(invariant.name());
                    if (invariant.status() == InvariantStatus.ERROR) {
                        detail.append(": ").append(invariant.detail());
                    }
                }
            }
            if (firstOperationFailure != null) {
                detail.append("\n\n  First operation error: ").append(describeOperationError("\n    Caused by: "));
            }
            return detail.toString();
        }
    }

    private final List<TrialResult> trials;
    private final int checkedConnections;
    private final boolean resetMissing;
    private final boolean springTransaction;
    private final Duration maxDelay;

    /** Creates a report that gives no hints about the setup. */
    RaceReport(List<TrialResult> trials, int checkedConnections) {
        this(trials, checkedConnections, false, false, Duration.ZERO);
    }

    /**
     * @param checkedConnections connections held at once by the pool check, or zero if it was not requested
     * @param resetMissing whether to mention a missing reset if a later trial is the first to fail
     * @param springTransaction whether a Spring transaction was open on the thread that started the run
     * @param maxDelay the longest delay of a start, or zero if all workers always started together
     */
    RaceReport(List<TrialResult> trials, int checkedConnections, boolean resetMissing, boolean springTransaction,
            Duration maxDelay) {
        this.trials = List.copyOf(trials);
        this.checkedConnections = checkedConnections;
        this.resetMissing = resetMissing;
        this.springTransaction = springTransaction;
        this.maxDelay = maxDelay;
    }

    /** {@return the completed trials, in order} */
    public List<TrialResult> trials() {
        return trials;
    }

    /** {@return how many trials showed a business-rule violation without any errors} */
    public long violatedTrials() {
        return trials.stream().filter(TrialResult::violated).count();
    }

    /** {@return how many trials had an operation or invariant evaluation error} */
    public long errorTrials() {
        return trials.stream().filter(trial -> trial.status() == TrialStatus.ERROR).count();
    }

    /** {@return the number of operations with this outcome, over all completed trials} */
    private long total(Outcome outcome) {
        return trials.stream().mapToLong(trial -> trial.counts().get(outcome)).sum();
    }

    /** {@return the first trial with a violation or error, if any} */
    public Optional<TrialResult> firstFailingTrial() {
        return trials.stream().filter(trial -> trial.status() != TrialStatus.OK).findFirst();
    }

    /**
     * Checks that no completed trial reported a violation or error.
     * @throws AssertionError if there was a violation or error
     */
    public void assertNoViolations() {
        if (firstFailingTrial().isPresent()) {
            throw new AssertionError(toString());
        }
    }

    @Override
    public String toString() {
        long violations = violatedTrials();
        long errors = errorTrials();
        if (trials.isEmpty()) {
            return "No trials completed.";
        }
        if (violations == 0 && errors == 0) {
            return "No violation seen in " + trials.size() + " trials. This is not proof that none can happen."
                    + describePass();
        }
        var text = new StringBuilder(violations == 0
                ? "ERROR in " + errors + " of " + trials.size() + " trials. Violated trials: 0."
                : "VIOLATED in " + violations + " of " + trials.size() + " trials. Error trials: " + errors + ".");
        long mixed = trials.stream().filter(trial -> trial.status() == TrialStatus.ERROR && trial.invariants().stream()
                .anyMatch(invariant -> invariant.status() == InvariantStatus.FAIL)).count();
        if (mixed != 0) {
            text.append("\nError trials that also failed a check: ").append(mixed).append('.');
        }
        var first = firstFailingTrial().orElseThrow();
        text.append("\n\nFirst failing trial: ").append(first.number()).append(first.describeDetails());
        if (!maxDelay.isZero()) {
            text.append("\n\n").append(describeStarts()).append(' ').append(describeStart(first.number()));
        }
        var hints = describeHints(first);
        return hints.isEmpty() ? text.toString() : text.append('\n').append(hints).toString();
    }

    private String describeStarts() {
        int delayed = trials.size() / 2; // Trials are numbered from one, and every even one has a delay.
        return "Planned start times: " + (trials.size() - delayed) + " trials together, " + delayed + " up to "
                + millis(TimeUnit.NANOSECONDS.convert(maxDelay)) + " apart.";
    }

    private String describeStart(int trial) {
        long delay = PgRace.plannedDelay(trial, maxDelay);
        return "In trial " + trial + ", " + (delay == 0 ? "both workers started together."
                : "worker " + (delay > 0 ? 2 : 1) + " was planned to start " + millis(Math.abs(delay)) + " later.");
    }

    private static String millis(long nanos) {
        return String.format(Locale.ROOT, "%.1f ms", nanos / 1e6);
    }

    private String describeHints(TrialResult first) {
        var hints = new StringBuilder();
        if (springTransaction && total(Outcome.ERROR) != 0) {
            hints.append(Hints.SPRING_TRANSACTION);
        }
        if (Hints.maybeRefusal(first.firstOperationFailure())) {
            hints.append(Hints.REJECTION);
        }
        if (resetMissing && first.violated() && first.number() > 1) {
            hints.append(Hints.RESET);
        }
        return hints.toString();
    }

    private String describePass() {
        var text = new StringBuilder("\n  Totals: ").append(total(Outcome.SUCCESS)).append(" successful, ")
                .append(total(Outcome.REJECTED)).append(" rejected, ")
                .append(total(Outcome.DB_CONFLICT)).append(" DB conflicts.");
        long idle = trials.stream().filter(trial -> trial.counts().get(Outcome.SUCCESS) == 0).count();
        if (idle != 0) {
            text.append("\n  Trials where no operation succeeded: ").append(idle).append('.');
        }
        return text.append(checkedConnections == 0
                ? "\n  Pool capacity: not checked. A pool smaller than the worker count can hide a race."
                : "\n  Pool capacity: " + checkedConnections + " connections held at once before the first trial.")
                .append(maxDelay.isZero() ? "" : "\n  " + describeStarts()).toString();
    }
}
