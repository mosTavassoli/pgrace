package io.github.mostavassoli.pgrace;

import java.util.Collections;
import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public final class RaceReport {
    public enum Outcome { SUCCESS, REJECTED, DB_CONFLICT, ERROR }

    public enum InvariantStatus { PASS, FAIL, ERROR }

    public enum TrialStatus { OK, VIOLATED, ERROR }

    /** Detail is empty unless the invariant could not be evaluated. */
    public record InvariantResult(String name, InvariantStatus status, String detail) {}

    /** Trial numbers start at one. A null expectedSuccesses means no count was specified.
     *  A null firstOperationFailure means no operation errored. */
    public record TrialResult(int number, Map<Outcome, Integer> counts,
                              List<InvariantResult> invariants, Integer expectedSuccesses,
                              Throwable firstOperationFailure) {
        public TrialResult {
            counts = Collections.unmodifiableMap(new EnumMap<>(counts));
            invariants = List.copyOf(invariants);
        }

        public boolean violated() {
            return status() == TrialStatus.VIOLATED;
        }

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

        /** The first operation error and its cause chain, or null if no operation errored. */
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

    public List<TrialResult> trials() {
        return trials;
    }

    public long violatedTrials() {
        return trials.stream().filter(TrialResult::violated).count();
    }

    public long errorTrials() {
        return trials.stream().filter(trial -> trial.status() == TrialStatus.ERROR).count();
    }

    public Optional<TrialResult> firstFailingTrial() {
        return trials.stream().filter(trial -> trial.status() != TrialStatus.OK).findFirst();
    }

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
