package io.github.mostavassoli.pgrace.example;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;
import java.time.LocalDate;
import java.util.EnumMap;
import java.util.Locale;
import java.util.function.Function;

import javax.sql.DataSource;

import io.github.mostavassoli.pgrace.RaceReport.Outcome;
import org.junit.jupiter.api.Test;

class DetectionMeasurement {
    private static final int TRIALS = 100;

    @Test
    void measureDetection() throws IOException, InterruptedException {
        var root = Path.of(System.getProperty("pgrace.repository"));
        var date = LocalDate.now();
        var os = System.getProperty("os.name");
        var platform = os.toLowerCase(Locale.ROOT).startsWith("windows") ? "windows"
                : os.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-");
        var results = root.resolve("results");
        Files.createDirectories(results);
        var output = results.resolve("detection-" + date + "-" + platform + ".md");

        var text = new StringBuilder("""
                # PostgreSQL race detection — %s

                - pgrace commit: `%s`
                - PostgreSQL image: `%s`
                - HikariCP maximum pool size: %d
                - Isolation: `READ COMMITTED`
                - Java: %s (%s)
                - OS: %s %s (%s)
                - CPU count available to Java: %d
                - Workload: %d operations × %d trials per shop, with a fresh PostgreSQL container per shop.
                - Shop run times cover the trials only, not container or schema setup.
                """.formatted(date, commit(root), ShopDatabase.IMAGE, ShopDatabase.POOL_SIZE,
                System.getProperty("java.runtime.version"), System.getProperty("java.vendor"),
                os, System.getProperty("os.version"), System.getProperty("os.arch"),
                Runtime.getRuntime().availableProcessors(), ShopDatabase.WORKERS, TRIALS));
        long start = System.nanoTime();
        measure(text, "NaiveShop", NaiveShop::new, false, "more than 50/100 violated trials");
        measure(text, "FixedShop", FixedShop::new, true, "0/100 violated trials and 0 ERROR outcomes");
        text.append("\nTotal measurement time (including container setup and teardown): ")
                .append(elapsed(start)).append(".\n");
        Files.writeString(output, text);
        System.out.println("Detection results: " + output);
    }

    private static void measure(StringBuilder text, String name, Function<DataSource, Shop> shop,
                                boolean fixed, String target) {
        text.append("\n## ").append(name).append("\n\n");
        long start = System.nanoTime();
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
                var report = ShopDatabase.race(pool, shop.apply(pool), TRIALS).run();
                var runTime = elapsed(runStart);
                var totals = new EnumMap<Outcome, Integer>(Outcome.class);
                for (var trial : report.trials()) {
                    trial.counts().forEach((outcome, count) -> totals.merge(outcome, count, Integer::sum));
                }
                long violated = report.violatedTrials();
                boolean met = fixed ? violated == 0 && totals.get(Outcome.ERROR) == 0 : violated > 50;
                text.append("""
                        - Violated trials: %d/%d
                        - Outcome totals: %s
                        - Run time: %s
                        - PLAN target (%s): **%s**.
                        """.formatted(violated, TRIALS, totals, runTime, target, met ? "met" : "missed"));
            }
        } catch (AssertionError | RuntimeException | SQLException failure) {
            text.append("- Run or cleanup did not complete (elapsed: ").append(elapsed(start))
                    .append("): ").append(failure.toString().replaceAll("\\R", " ")).append('\n')
                    .append("- PLAN target (").append(target).append("): not verified.\n");
        }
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
