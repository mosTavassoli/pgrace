package booking.harness;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.testcontainers.postgresql.PostgreSQLContainer;

final class DiagnosticCapture {
    private record Query(String label, String sql) {}

    private static final List<Query> DEADLINE = List.of(
            new Query("pg_stat_activity and pg_blocking_pids()", """
                    SELECT clock_timestamp() AS captured_utc, pid, application_name, state, xact_start, query_start,
                           wait_event_type, wait_event, backend_xid, backend_xmin, pg_blocking_pids(pid) AS blockers, query
                    FROM pg_stat_activity WHERE datname = current_database() ORDER BY pid
                    """),
            new Query("pg_locks", """
                    SELECT clock_timestamp() AS captured_utc, l.*
                    FROM pg_locks l
                    WHERE pid IN (SELECT pid FROM pg_stat_activity WHERE datname = current_database())
                    ORDER BY pid, granted, locktype, transactionid
                    """),
            new Query("Post-deadline committed snapshot — NOT a trial result", """
                    SELECT clock_timestamp() AS captured_utc,
                           coalesce(jsonb_agg(to_jsonb(booking) ORDER BY id), '[]'::jsonb) AS committed_rows
                    FROM booking
                    """));

    static void settings(StudyDb db, Path file) throws Exception {
        try (var log = new PrintWriter(Files.newBufferedWriter(file));
             var connection = db.source().getConnection(); var sql = connection.createStatement()) {
            sql.setQueryTimeout(5);
            query(log, sql, new Query("Unchanged PostgreSQL settings", """
                    SELECT name, setting, unit, source FROM pg_settings
                    WHERE name IN ('deadlock_timeout','lock_timeout','statement_timeout',
                                   'log_lock_waits','log_min_messages','max_connections','server_version')
                    ORDER BY name
                    """));
        }
    }

    static void deadline(int trial, StudyDb db, long a, long b, Path evidence, PrintWriter log) {
        log.printf("diagnostic trial=%d deadline capture start utc=%s%n", trial, Instant.now());
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var database = workers.submit(() -> snapshot(db, evidence, log));
            var dumpA = workers.submit(() -> dump(a, evidence.resolve("exclusion-A.jstack"), log));
            var dumpB = workers.submit(() -> dump(b, evidence.resolve("exclusion-B.jstack"), log));
            for (var task : List.of(database, dumpA, dumpB)) task.get();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            log.println("Diagnostic capture interrupted: " + interrupted);
        } catch (Exception failure) {
            log.println("Diagnostic capture failed: " + failure);
        }
        log.printf("diagnostic trial=%d deadline capture end utc=%s%n", trial, Instant.now());
    }

    private static void snapshot(StudyDb db, Path evidence, PrintWriter parent) {
        try (var log = new PrintWriter(Files.newBufferedWriter(evidence.resolve("deadline-db.tsv")));
             var connection = db.source().getConnection(); var sql = connection.createStatement()) {
            sql.setQueryTimeout(5);
            for (var query : DEADLINE) {
                try {
                    query(log, sql, query);
                } catch (Exception failure) {
                    failure.printStackTrace(log);
                    parent.println("Diagnostic query failed: " + query.label() + ": " + failure);
                }
            }
        } catch (Exception failure) {
            parent.println("Diagnostic database capture failed: " + failure);
        }
    }

    private static void query(PrintWriter log, Statement sql, Query query) throws Exception {
        log.printf("# %s | host_utc=%s%n", query.label(), Instant.now());
        try (var rows = sql.executeQuery(query.sql())) {
            var meta = rows.getMetaData();
            for (int i = 1; i <= meta.getColumnCount(); i++) {
                if (i > 1) log.print('\t');
                log.print(meta.getColumnLabel(i));
            }
            log.println();
            while (rows.next()) {
                for (int i = 1; i <= meta.getColumnCount(); i++) {
                    if (i > 1) log.print('\t');
                    var value = rows.getString(i);
                    if (value != null) log.print(value.replace("\\", "\\\\").replace("\t", "\\t")
                            .replace("\n", "\\n").replace("\r", "\\r"));
                }
                log.println();
            }
            log.flush();
        }
    }

    private static void dump(long pid, Path output, PrintWriter log) {
        var binary = Path.of(System.getProperty("java.home"), "bin", "jstack");
        if (!Files.exists(binary)) binary = binary.resolveSibling("jstack.exe");
        log.printf("diagnostic jstack pid=%d start utc=%s%n", pid, Instant.now());
        try {
            var process = new ProcessBuilder(binary.toString(), "-l", Long.toString(pid))
                    .redirectErrorStream(true).redirectOutput(output.toFile()).start();
            try {
                if (!process.waitFor(10, TimeUnit.SECONDS)) {
                    log.printf("diagnostic jstack pid=%d timed out utc=%s%n", pid, Instant.now());
                } else {
                    log.printf("diagnostic jstack pid=%d exit=%d utc=%s%n", pid, process.exitValue(), Instant.now());
                }
            } finally {
                if (process.isAlive()) process.destroyForcibly();
            }
        } catch (IOException failure) {
            log.println("Diagnostic jstack failed for " + pid + ": " + failure);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            log.println("Diagnostic jstack interrupted for " + pid);
        }
    }

    static void serverLog(PostgreSQLContainer postgres, Path evidence, PrintWriter log) {
        log.printf("diagnostic PostgreSQL server log capture utc=%s%n", Instant.now());
        try {
            Files.writeString(evidence.resolve("postgresql.log"), postgres.getLogs());
        } catch (Exception failure) {
            log.println("Diagnostic PostgreSQL log capture failed: " + failure);
        }
    }

    private DiagnosticCapture() {}
}
