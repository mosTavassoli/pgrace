package io.github.mostavassoli.pgrace;

import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public final class RaceReport {
    public enum Outcome { SUCCESS, REJECTED, DB_CONFLICT, ERROR }

    public enum InvariantStatus { PASS, FAIL, ERROR }

    /** Detail is empty unless the invariant could not be evaluated. */
    public record InvariantResult(String name, InvariantStatus status, String detail) {}

    /** Trial numbers start at one. A null expectedSuccesses means no count was specified. */
    public record TrialResult(int number, Map<Outcome, Integer> counts,
                              List<InvariantResult> invariants, Integer expectedSuccesses,
                              String firstOperationError) {
        public TrialResult {
            counts = Collections.unmodifiableMap(new EnumMap<>(counts));
            invariants = List.copyOf(invariants);
        }

        public boolean violated() {
            return counts.get(Outcome.ERROR) != 0
                    || (expectedSuccesses != null && !expectedSuccesses.equals(counts.get(Outcome.SUCCESS)))
                    || invariants.stream().anyMatch(result -> result.status() != InvariantStatus.PASS);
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

    public Optional<TrialResult> firstFailingTrial() {
        return trials.stream().filter(TrialResult::violated).findFirst();
    }

    public void assertNoViolations() {
        if (firstFailingTrial().isPresent()) {
            throw new AssertionError(toString());
        }
    }

    @Override
    public String toString() {
        long violations = violatedTrials();
        if (violations == 0) {
            return "No violation seen in " + trials.size() + " trials. This is not proof that none can happen.";
        }
        return "VIOLATED in " + violations + " of " + trials.size() + " trials. First failing trial: "
                + firstFailingTrial().orElseThrow();
    }
}
