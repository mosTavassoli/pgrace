package io.github.mostavassoli.pgrace.example;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.SQLException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.EnumMap;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Function;

import javax.sql.DataSource;

import io.github.mostavassoli.pgrace.RaceAbortedError;
import io.github.mostavassoli.pgrace.RaceReport;
import io.github.mostavassoli.pgrace.RaceReport.InvariantStatus;
import io.github.mostavassoli.pgrace.RaceReport.Outcome;
import io.github.mostavassoli.pgrace.ThrowingRunnable;
import org.junit.jupiter.api.Test;

class DetectionMeasurement {
    private static final int TRIALS = 100;

    @Test
    void measureDetection() throws Throwable {
        var root = Path.of(System.getProperty("pgrace.repository"));
        var date = LocalDateTime.now();
        var os = System.getProperty("os.name");
        var platform = os.toLowerCase(Locale.ROOT).startsWith("windows") ? "windows"
                : os.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-");
        var results = root.resolve("results");
        Files.createDirectories(results);
        var stamp = date.format(DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HHmmss-SSS", Locale.ROOT));
        var id = UUID.randomUUID().toString().substring(0, 8);
        var output = results.resolve("detection-" + stamp + "-" + id + "-" + platform + ".md");

        var text = new StringBuilder("""
                # PostgreSQL race detection — %s

                - PostgreSQL image: `%s`
                - HikariCP maximum pool size: %d
                - Isolation: `READ COMMITTED`
                - Java: %s (%s)
                - OS: %s %s (%s)
                - CPU count available to Java: %d
                - Workload: %d operations × %d trials per shop, with a fresh PostgreSQL container per shop.
                - Shop run times cover the trials only, not container or schema setup.
                """.formatted(date.toLocalDate(), ShopDatabase.IMAGE, ShopDatabase.POOL_SIZE,
                System.getProperty("java.runtime.version"), System.getProperty("java.vendor"),
                os, System.getProperty("os.version"), System.getProperty("os.arch"),
                Runtime.getRuntime().availableProcessors(), ShopDatabase.WORKERS, TRIALS));
        writeEvidence(output, text, () -> {
            text.append("- pgrace commit: `").append(commit(root)).append("`\n");
            measure(text, "NaiveShop", NaiveShop::new, false, "more than 50/100 violated trials and 0 error trials");
            measure(text, "FixedShop", FixedShop::new, true, "0/100 violated trials and 0 error trials");
        });
    }

    static void writeEvidence(Path output, StringBuilder text, ThrowingRunnable measurement) throws Throwable {
        long start = System.nanoTime();
        Throwable failure = null;
        try {
            measurement.run();
        } catch (Throwable problem) {
            failure = problem;
            text.append("\nMeasurement failed: ").append(problem.toString().replaceAll("\\R", " ")).append('\n');
        }
        text.append("\nTotal measurement time (including container setup and teardown): ")
                .append(elapsed(start)).append(".\n");
        // PgRace restores interruption on abort. Clear it only while saving the evidence.
        boolean interrupted = Thread.interrupted();
        try {
            Files.writeString(output, text, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            System.out.println("Detection results: " + output);
        } catch (IOException writeFailure) {
            if (failure == null) {
                throw writeFailure;
            }
            failure.addSuppressed(writeFailure);
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    private static void measure(StringBuilder text, String name, Function<DataSource, Shop> shop,
                                boolean fixed, String target) throws SQLException {
        text.append("\n## ").append(name).append("\n\n");
        try (var postgres = ShopDatabase.container()) {
            postgres.start();
            try (var pool = ShopDatabase.pool(postgres)) {
                ShopDatabase.createSchema(pool);
                try (var connection = pool.getConnection(); var statement = connection.createStatement();
                     var rows = statement.executeQuery("SHOW server_version")) {
                    rows.next();
                    text.append("- PostgreSQL server version: `").append(rows.getString(1)).append("`\n");
                }
                long runStart = System.nanoTime();
                RaceReport report;
                try {
                    report = ShopDatabase.race(pool, shop.apply(pool), TRIALS).run();
                } catch (RaceAbortedError abort) {
                    var partial = abort.partialReport();
                    appendSummary(text, partial, elapsed(runStart));
                    text.append("- PLAN target (").append(target).append("): **missed** (run aborted).\n");
                    if (!partial.trials().isEmpty()) {
                        text.append("\nCompleted trial evidence:\n\n```text\n");
                        for (var trial : partial.trials()) {
                            text.append(trial).append("\n\n");
                        }
                        text.append("```\n");
                    }
                    throw abort;
                }
                appendSummary(text, report, elapsed(runStart));
                boolean met = meetsTarget(fixed, report.violatedTrials(), report.errorTrials());
                text.append("- PLAN target (").append(target).append("): **")
                        .append(met ? "met" : "missed").append("**.\n");
                if (report.errorTrials() != 0) {
                    report.assertNoViolations();
                }
            }
        }
    }

    static boolean meetsTarget(boolean fixed, long violatedTrials, long errorTrials) {
        return errorTrials == 0 && (fixed ? violatedTrials == 0 : violatedTrials > 50);
    }

    private static void appendSummary(StringBuilder text, RaceReport report, String runTime) {
        var totals = new EnumMap<Outcome, Integer>(Outcome.class);
        for (var outcome : Outcome.values()) {
            totals.put(outcome, 0);
        }
        for (var trial : report.trials()) {
            trial.counts().forEach((outcome, count) -> totals.merge(outcome, count, Integer::sum));
        }
        long invariantErrors = report.trials().stream().flatMap(trial -> trial.invariants().stream())
                .filter(invariant -> invariant.status() == InvariantStatus.ERROR).count();
        text.append("""
                - Completed trials: %d/%d
                - Violated trials: %d/%d
                - Error trials: %d/%d
                - Outcome totals: %s
                - Invariant errors: %d
                - Run time: %s
                """.formatted(report.trials().size(), TRIALS, report.violatedTrials(), TRIALS,
                report.errorTrials(), TRIALS, totals, invariantErrors, runTime));
    }

    private static String elapsed(long start) {
        var duration = Duration.ofNanos(System.nanoTime() - start);
        return String.format(Locale.ROOT, "%.3f s", duration.toMillis() / 1000.0);
    }

    private static String commit(Path root) throws IOException, InterruptedException {
        var process = new ProcessBuilder("git", "rev-parse", "HEAD").directory(root.toFile())
                .redirectErrorStream(true).start();
        String output;
        try (var stream = process.getInputStream()) {
            output = new String(stream.readAllBytes(), StandardCharsets.UTF_8).trim();
        }
        if (process.waitFor() != 0) {
            throw new IOException("Cannot read pgrace commit: " + output);
        }
        return output;
    }
}
