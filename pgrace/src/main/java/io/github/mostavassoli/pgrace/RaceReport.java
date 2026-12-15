package io.github.mostavassoli.pgrace;

import java.util.Collections;
import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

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

    /** The result of one invariant query. */
    public enum InvariantStatus {
        /** The query returned true. */
        PASS,
        /** The query returned false. */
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
     * The evidence for one invariant.
     * @param name the invariant label
     * @param status the result of the query
     * @param detail an explanation when the invariant could not be evaluated, otherwise empty
     */
    public record InvariantResult(String name, InvariantStatus status, String detail) {}

    /**
     * The evidence for one completed trial.
     * @param number the trial number, starting at one
     * @param counts the operation counts by outcome
     * @param invariants the invariant results in declaration order
     * @param expectedSuccesses the expected count, or {@code null} if none was specified
     * @param firstOperationFailure the first unexpected operation failure, or {@code null}
     */
    public record TrialResult(int number, Map<Outcome, Integer> counts,
                              List<InvariantResult> invariants, Integer expectedSuccesses,
                              Throwable firstOperationFailure) {
        /** Creates a trial result with copies of its counts and invariant results. */
        public TrialResult {
            counts = Collections.unmodifiableMap(new EnumMap<>(counts));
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

    RaceReport(List<TrialResult> trials) {
        this.trials = List.copyOf(trials);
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
        if (violations == 0 && errors == 0) {
            return "No violation seen in " + trials.size() + " trials. This is not proof that none can happen.";
        }
        var first = firstFailingTrial().orElseThrow();
        return "VIOLATED in " + violations + " of " + trials.size() + " trials. Error trials: " + errors
                + ".\n\nFirst failing trial: " + first.number() + first.describeDetails();
    }
}
