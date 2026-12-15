package io.github.mostavassoli.pgrace;

/** The race could not finish. An unfinished trial is not included in the partial report. */
public final class RaceAbortedError extends AssertionError {
    private final transient RaceReport partialReport;

    RaceAbortedError(String reason, Throwable cause, RaceReport partialReport, int plannedTrials) {
        super(reason + "; run aborted after " + partialReport.trials().size() + " of " + plannedTrials
                + " trials completed.\n\nPartial report:\n" + partialReport, cause);
        this.partialReport = partialReport;
    }

    public RaceReport partialReport() {
        return partialReport;
    }
}
