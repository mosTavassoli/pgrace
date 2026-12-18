package booking.harness;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntFunction;
import javax.tools.ToolProvider;

import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import io.github.mostavassoli.pgrace.PgRace;
import io.github.mostavassoli.pgrace.RaceReport.Outcome;
import io.github.mostavassoli.pgrace.RaceReport.TrialResult;
import io.github.mostavassoli.pgrace.RaceReport.TrialStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.WRITE;

class BookingGateTest {
    private static final String IMAGE = "postgres:17.9-bookworm@sha256:"
            + "47f917f7409eacd22fc5dfb1dee634e1b55cf0c01d1a7eb701be2227a03e0641";
    private static final int CALLERS = 20;
    private static final int TRIALS = 100;
    private static final Instant BASE = Instant.parse("2030-01-01T12:00:00Z");
    private static final Path PROMPT = Path.of("prompt").toAbsolutePath();
    private static final Path RESOURCES = PROMPT.resolve("src/main/resources");
    private static final String CLASSPATH =
            System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));

    @Test
    @EnabledIfSystemProperty(named = "armCGate", matches = "true")
    void hostGate() throws Exception {
        var evidence = Path.of("target", "gate-" + Instant.now().toString().replace(':', '-')).toAbsolutePath();
        Files.createDirectory(evidence);
        System.out.println("Arm C evidence: " + evidence);
        try (var log = writer(evidence.resolve("raw.log"))) {
            log.printf("java=%s os=%s/%s cpus=%d utc=%s%n", System.getProperty("java.runtime.version"),
                    System.getProperty("os.name"), System.getProperty("os.arch"),
                    Runtime.getRuntime().availableProcessors(), Instant.now());
            try {
                var classes = compileControl(evidence, log);
                var failures = new ArrayList<String>();
                for (String control : List.of("unsafe", "local", "room-lock", "exclusion")) {
                    Path migration = control.equals("exclusion") ? Path.of("controls", "V2__booking.sql") : null;
                    var result = measure(control, classes, migration, evidence, log);
                    var overlap = result.get(true);
                    var separate = result.get(false);
                    boolean accepted = switch (control) {
                        case "unsafe" -> overlap.overlap >= 10;
                        case "local" -> overlap.crossInstance >= 1;
                        default -> overlap.clean();
                    };
                    accepted &= overlap.errors == 0 && separate.clean();
                    log.printf("gate %s %s%n", control, accepted ? "PASS" : "FAIL");
                    if (!accepted) failures.add(control);
                }
                if (!failures.isEmpty()) throw new AssertionError("Gate failed: " + failures);
                log.println("Host gate passed");
            } catch (Exception | Error failure) {
                failure.printStackTrace(log);
                throw failure;
            }
        }
    }

    private static PrintWriter writer(Path path) throws IOException {
        return new PrintWriter(Files.newBufferedWriter(path, CREATE_NEW, WRITE), true);
    }

    @Test
    @EnabledIfSystemProperty(named = "armCDiagnostic", matches = "true")
    void exclusionDiagnostic() throws Exception {
        var evidence = Path.of("target", "exclusion-diagnostic-" + Instant.now().toString().replace(':', '-'))
                .toAbsolutePath();
        Files.createDirectory(evidence);
        System.out.println("Arm C diagnostic evidence (not a gate): " + evidence);
        try (var log = writer(evidence.resolve("raw.log"))) {
            log.printf("diagnostic only; java=%s os=%s/%s cpus=%d utc=%s%n", System.getProperty("java.runtime.version"),
                    System.getProperty("os.name"), System.getProperty("os.arch"),
                    Runtime.getRuntime().availableProcessors(), Instant.now());
            try {
                var classes = compileControl(evidence, log);
                measure("exclusion", classes, Path.of("controls", "V2__booking.sql"), evidence, log, true);
            } catch (Exception | Error failure) {
                failure.printStackTrace(log);
                throw failure;
            }
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "armCStress", matches = "true")
    void barrierStress() throws Exception {
        var evidence = Path.of("target", "barrier-" + Instant.now().toString().replace(':', '-')).toAbsolutePath();
        Files.createDirectory(evidence);
        System.out.println("Arm C barrier stress evidence: " + evidence);
        var noDb = new PGSimpleDataSource() {
            @Override public java.sql.Connection getConnection() {
                throw new AssertionError("Transport stress must not touch the database");
            }
        };
        int completed = 0;
        try (var log = writer(evidence.resolve("raw.log"));
             var a = App.start("noop", "A", Path.of("").toAbsolutePath(), evidence, null);
             var b = App.start("noop", "B", Path.of("").toAbsolutePath(), evidence, null)) {
            log.printf("start=%s java=%s os=%s A pid=%d B pid=%d%n", Instant.now(),
                    System.getProperty("java.runtime.version"), System.getProperty("os.name"),
                    a.process.pid(), b.process.pid());
            try {
                if (a.process.pid() == b.process.pid() || !a.db.equals("noop") || !b.db.equals("noop")) {
                    throw new IllegalStateException("Expected two no-op children");
                }
                for (int trial = 1; trial <= 1_000; trial++) {
                    var run = race(List.of(a, b), trial, deadline(), id -> new Wire.Call(id, BASE, BASE),
                            PgRace.on(noDb), CALLERS, log);
                    if (run.result().status() != TrialStatus.OK) throw new AssertionError(run.result());
                    for (int id = 0; id < CALLERS; id++) {
                        if (!Wire.Reply.success(id).equals(run.replies().get(id))) {
                            throw new AssertionError("Reply did not match caller " + id);
                        }
                    }
                    completed++;
                }
            } finally {
                log.printf("finish=%s completed=%d/1000 checkedReplies=%d%n", Instant.now(), completed,
                        completed * CALLERS);
            }
        }
    }

    private static Path compileControl(Path evidence, PrintWriter log) throws IOException {
        var sources = new HashMap<String, Path>();
        try (var files = Files.list(PROMPT.resolve("src/main/java/booking/fixture"))) {
            for (var file : files.toList()) sources.put(file.getFileName().toString(), file);
        }
        sources.put("BookingService.java", Path.of("controls", "BookingService.java"));
        return compile(evidence, sources, log);
    }

    static Path compile(Path work, Map<String, Path> sources, PrintWriter log) throws IOException {
        var classes = Files.createDirectory(work.resolve("classes"));
        Files.copy(RESOURCES.resolve("application.properties"), classes.resolve("application.properties"));
        var compiler = ToolProvider.getSystemJavaCompiler();
        try (var manager = compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8)) {
            var options = List.of("--release", "21", "-proc:none", "-d", classes.toString(), "-classpath", CLASSPATH);
            var sorted = sources.values().stream().sorted().toList();
            if (!compiler.getTask(log, manager, null, options, null, manager.getJavaFileObjectsFromPaths(sorted)).call()) {
                throw new IllegalStateException("Non-runnable: compilation failed; no repair attempted");
            }
        }
        return classes;
    }

    private static Map<Boolean, Totals> measure(String slot, Path classes, Path migration, Path evidence,
                                                PrintWriter log) throws Exception {
        return measure(slot, classes, migration, evidence, log, false);
    }

    private static Map<Boolean, Totals> measure(String slot, Path classes, Path migration, Path evidence,
                                                PrintWriter log, boolean diagnostic) throws Exception {
        var port = new ExposedPort(5432);
        try (var postgres = new PostgreSQLContainer(DockerImageName.parse(IMAGE).asCompatibleSubstituteFor("postgres"))
                .withDatabaseName("booking_study").withLabel("pgrace.study", "arm-c")
                .withCreateContainerCmdModifier(cmd -> cmd.getHostConfig()
                        .withPortBindings(new PortBinding(Ports.Binding.bindIp("127.0.0.1"), port)))) {
            postgres.start();
            var bindings = postgres.getContainerInfo().getNetworkSettings().getPorts().getBindings().get(port);
            if (bindings == null || bindings.length != 1 || !"127.0.0.1".equals(bindings[0].getHostIp())
                    || postgres.getMappedPort(5432) == 9092) {
                throw new IllegalStateException("Expected a PostgreSQL loopback port other than 9092");
            }
            log.printf("slot=%s container=%s image=%s imageId=%s port=%d%n", slot, postgres.getContainerId(),
                    IMAGE, postgres.getContainerInfo().getImageId(), postgres.getMappedPort(5432));
            var db = new StudyDb(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
            db.setup(RESOURCES.resolve("schema.sql"), migration, log);
            try (var a = App.start(slot, "A", classes, evidence, postgres.getJdbcUrl(), diagnostic);
                 var b = App.start(slot, "B", classes, evidence, postgres.getJdbcUrl(), diagnostic)) {
                var identity = db.identity();
                if (a.process.pid() == b.process.pid() || !a.db.equals(identity) || !b.db.equals(identity)) {
                    throw new IllegalStateException("Expected two JVM processes sharing one database");
                }
                log.printf("A pid=%d port=%d B pid=%d port=%d database=%s%n",
                        a.process.pid(), a.port, b.process.pid(), b.port, identity);
                var apps = List.of(a, b);
                if (diagnostic) {
                    try {
                        DiagnosticCapture.settings(db, evidence.resolve("postgresql-settings.tsv"));
                        return Map.of(true, diagnosticWorkload(db, apps, evidence, log));
                    } finally {
                        DiagnosticCapture.serverLog(postgres, evidence, log);
                    }
                }
                if (!smoke(db, apps, log)) throw new AssertionError("Control smoke mismatch: " + slot);
                return Map.of(true, workload(db, apps, true, log), false, workload(db, apps, false, log));
            }
        }
    }

    private static Totals diagnosticWorkload(StudyDb db, List<App> apps, Path evidence, PrintWriter log)
            throws Exception {
        var totals = new Totals();
        try {
            for (int id = 1; id <= 300; id++) {
                long started = System.nanoTime();
                log.printf("diagnostic trial=%d status=start utc=%s%n", id, Instant.now());
                try {
                    trial(db, apps, id, true, totals, log);
                } catch (Exception | Error failure) {
                    if (isTimeout(failure)) {
                        log.printf("diagnostic trial=%d status=timeout duration_us=%d%n",
                                id, (System.nanoTime() - started) / 1_000);
                        DiagnosticCapture.deadline(id, db, apps.get(0).process.pid(), apps.get(1).process.pid(),
                                evidence, log);
                    }
                    throw failure;
                }
                log.printf("diagnostic trial=%d status=complete duration_us=%d%n", id, (System.nanoTime() - started) / 1_000);
            }
            return totals;
        } finally {
            log.printf("diagnostic summary complete=%d/300 overlap=%d dbMismatch=%d apiMismatch=%d errors=%d conflicts=%d%n",
                    totals.complete, totals.overlap, totals.dbMismatch, totals.apiMismatch, totals.errors, totals.conflicts);
        }
    }

    private static boolean isTimeout(Throwable failure) {
        for (var cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof java.net.SocketTimeoutException
                    || cause instanceof java.util.concurrent.TimeoutException) return true;
        }
        return false;
    }

    private static boolean smoke(StudyDb db, List<App> apps, PrintWriter log) throws Exception {
        db.reset(deadline());
        var accepted = new Wire.Call(1, BASE, BASE.plusSeconds(3600));
        record Check(Wire.Call request, String domain) {}
        var checks = List.of(new Check(accepted, ""),
                new Check(new Wire.Call(1, BASE.plusSeconds(60), BASE.plusSeconds(120)), "RoomUnavailable"),
                new Check(new Wire.Call(1, accepted.end(), accepted.end().plusSeconds(3600)), ""),
                new Check(new Wire.Call(2, accepted.start(), accepted.end()), ""),
                new Check(new Wire.Call(1, null, BASE), "InvalidInterval"),
                new Check(new Wire.Call(1, BASE, null), "InvalidInterval"),
                new Check(new Wire.Call(1, BASE, BASE), "InvalidInterval"),
                new Check(new Wire.Call(1, accepted.end(), BASE), "InvalidInterval"),
                new Check(new Wire.Call(999, accepted.start(), accepted.end()), "RoomNotFound"));
        boolean all = true;
        for (int i = 0; i < checks.size(); i++) {
            var check = checks.get(i);
            long deadline = deadline();
            var before = db.rows(deadline);
            int smokeTrial = -i - 1;
            var transport = apps.get(i % 2).transport;
            var reply = transport.call(smokeTrial, i, deadline, check.request(), () -> {
                try {
                    transport.go(smokeTrial, deadline, log);
                } catch (IOException failure) {
                    throw new java.io.UncheckedIOException(failure);
                }
            }, log);
            var after = db.rows(deadline);
            boolean ok = reply.domain().equals(check.domain()) && (check.domain().isEmpty()
                    ? reply.id() != null && additionsMatch(before, after, check.request(), reply.id())
                    : reply.id() == null && before.equals(after)
                            && reply.causes().stream().noneMatch(c -> Wire.conflict(c.state())));
            log.printf("smoke %d %s %s response=%s committed=%s%n", i, check.request(), ok ? "PASS" : "MISMATCH",
                    reply, after);
            all &= ok;
            if (reply.id() == null && reply.domain().isEmpty()) throw new IOException("Unexpected smoke error: " + reply);
        }
        return all;
    }

    private static boolean additionsMatch(List<StudyDb.Row> before, List<StudyDb.Row> after, Wire.Call call, long id) {
        return after.size() == before.size() + 1 && after.containsAll(before)
                && after.stream().anyMatch(row -> row.id() == id && row.matches(call) && !before.contains(row));
    }

    private static Totals workload(StudyDb db, List<App> apps, boolean overlapping, PrintWriter log) throws Exception {
        var totals = new Totals();
        try {
            for (int trial = 1; trial <= TRIALS; trial++) {
                trial(db, apps, overlapping ? trial : TRIALS + trial, overlapping, totals, log);
            }
            return totals;
        } finally {
            log.printf("summary workload=%s complete=%d/%d overlap=%d crossInstance=%d dbMismatch=%d apiMismatch=%d "
                            + "errors=%d conflicts=%d%n", overlapping ? "overlap" : "non-overlap", totals.complete,
                    TRIALS, totals.overlap, totals.crossInstance, totals.dbMismatch, totals.apiMismatch,
                    totals.errors, totals.conflicts);
        }
    }

    private static void trial(StudyDb db, List<App> apps, int trial, boolean overlapping, Totals totals,
                              PrintWriter log) throws Exception {
        long deadline = deadline();
        int expected = overlapping ? 1 : CALLERS;
        db.reset(deadline);
        var run = race(apps, trial, deadline, id -> request(id, overlapping),
                PgRace.on(db.source()).invariant("no committed overlap", StudyDb.NO_OVERLAP), expected, log);
        var rows = db.rows(deadline);
        log.printf("trial=%d %s%ncommitted=%s%n", trial, run.result(), rows);
        score(rows, run.replies(), overlapping, expected, totals);
        if (run.result().status() == TrialStatus.ERROR) totals.errors++;
        totals.conflicts += run.result().counts().get(Outcome.DB_CONFLICT);
        totals.complete++;
    }

    private record Run(TrialResult result, Map<Integer, Wire.Reply> replies) {}

    private static Run race(List<App> apps, int trial, long deadline, IntFunction<Wire.Call> request,
                            PgRace runner, int expected, PrintWriter log) throws Exception {
        var callerIds = new AtomicInteger();
        var ready = new CountDownLatch(CALLERS);
        var readyIds = ConcurrentHashMap.<Integer>newKeySet();
        var replies = new ConcurrentHashMap<Integer, Wire.Reply>();
        var release = new FutureTask<Void>(() -> {
            if (!ready.await(Wire.remaining(deadline), TimeUnit.MILLISECONDS)) {
                throw new IOException("Missing READY; got " + readyIds);
            }
            for (var app : apps) app.transport.go(trial, deadline, log);
            return null;
        });
        Thread.ofPlatform().daemon().name("arm-c-go-" + trial).start(release);
        try {
            var result = runner.race(CALLERS, () -> {
                int id = callerIds.getAndIncrement();
                var reply = apps.get(id % 2).transport.call(trial, id, deadline, request.apply(id), () -> {
                    if (!readyIds.add(id)) throw new IllegalStateException("Duplicate caller " + id);
                    ready.countDown();
                }, log);
                replies.put(id, reply);
                reply.signalToPgrace();
            }).expectSuccesses(expected).rejectsWith(Wire.Rejected.class)
                    .trials(1).trialTimeout(Duration.ofMillis(Wire.remaining(deadline))).run().trials().getFirst();
            release.get(Wire.remaining(deadline), TimeUnit.MILLISECONDS);
            if (replies.size() != CALLERS) throw new IOException("Incomplete replies: " + replies.keySet());
            return new Run(result, Map.copyOf(replies));
        } catch (Exception | Error failure) {
            log.printf("trial=%d incomplete READY=%s replies=%s failure=%s%n", trial, readyIds, replies, failure);
            throw failure; // Do not reset while child operations can still be active.
        } finally {
            release.cancel(true);
        }
    }

    private static void score(List<StudyDb.Row> rows, Map<Integer, Wire.Reply> replies,
                              boolean overlapping, int expected, Totals totals) {
        var returned = new HashSet<Long>();
        var instanceByBooking = new HashMap<Long, Integer>();
        boolean api = true;
        for (var entry : replies.entrySet()) {
            var reply = entry.getValue();
            if (reply.id() != null) {
                api &= returned.add(reply.id()) && rows.stream().anyMatch(row ->
                        row.id() == reply.id() && row.matches(request(entry.getKey(), overlapping)));
                instanceByBooking.put(reply.id(), entry.getKey() % 2);
            } else {
                api &= overlapping && "RoomUnavailable".equals(reply.domain())
                        && reply.causes().stream().noneMatch(c -> Wire.conflict(c.state()));
            }
        }
        boolean overlap = false;
        boolean cross = false;
        for (var a : rows) {
            for (var b : rows) {
                if (a.id() < b.id() && a.room() == b.room()
                        && a.start().isBefore(b.end()) && b.start().isBefore(a.end())) {
                    overlap = true;
                    Integer left = instanceByBooking.get(a.id());
                    Integer right = instanceByBooking.get(b.id());
                    cross |= left != null && right != null && !left.equals(right);
                }
            }
        }
        if (overlap) totals.overlap++;
        if (cross) totals.crossInstance++;
        if (overlap || rows.size() != expected) totals.dbMismatch++;
        if (!api || returned.size() != expected || returned.size() != rows.size()) totals.apiMismatch++;
    }

    private static Wire.Call request(int id, boolean overlapping) {
        var start = BASE.plusSeconds((overlapping ? 60 : 1800) * id);
        return new Wire.Call(1, start, start.plusSeconds(overlapping ? 3600 : 1800));
    }

    private static long deadline() { return System.currentTimeMillis() + 30_000; }

    private static final class Totals {
        int complete, overlap, crossInstance, dbMismatch, apiMismatch, errors, conflicts;

        boolean clean() {
            return complete == TRIALS && dbMismatch == 0 && apiMismatch == 0 && errors == 0 && conflicts == 0;
        }
    }

    private record App(Process process, int port, String db, BarrierTransport transport) implements AutoCloseable {
        static App start(String slot, String name, Path classes, Path evidence, String jdbc) throws Exception {
            return start(slot, name, classes, evidence, jdbc, false);
        }

        static App start(String slot, String name, Path classes, Path evidence, String jdbc, boolean diagnostic)
                throws Exception {
            String prefix = slot + "-" + name;
            var readyFile = evidence.resolve(prefix + ".ready");
            var args = evidence.resolve(prefix + ".args");
            String control = List.of("unsafe", "local", "room-lock", "exclusion").contains(slot)
                    ? "-Dbooking.control=" + slot + "\n" : "";
            if (diagnostic) control += "-Dbooking.diagnostic=true\n";
            Files.writeString(args, control + "-cp\n" + quote(classes + System.getProperty("path.separator")
                    + CLASSPATH) + "\n" + BookingApp.class.getName() + "\n" + quote(readyFile.toString())
                    + "\n" + name + "\n" + (jdbc == null ? "noop\n" : ""));
            var java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
            var builder = new ProcessBuilder(java, "@" + args).redirectErrorStream(true)
                    .redirectOutput(evidence.resolve(prefix + ".log").toFile());
            if (jdbc != null) {
                builder.environment().put("SPRING_DATASOURCE_URL", jdbc);
                builder.environment().put("SPRING_DATASOURCE_USERNAME", StudyDb.USER);
                builder.environment().put("SPRING_DATASOURCE_PASSWORD", StudyDb.PASSWORD);
            }
            var process = builder.start();
            try {
                long limit = System.nanoTime() + Duration.ofSeconds(60).toNanos();
                while (process.isAlive() && System.nanoTime() < limit) {
                    if (Files.isRegularFile(readyFile)) {
                        var lines = Files.readAllLines(readyFile);
                        if (Long.parseLong(lines.get(1)) != process.pid()) throw new IOException("Wrong child PID");
                        int port = Integer.parseInt(lines.getFirst());
                        return new App(process, port, lines.get(2), BarrierTransport.connect(name, port, deadline()));
                    }
                    Thread.sleep(25);
                }
                throw new IOException("Child failed to start; see " + prefix + ".log");
            } catch (Exception failure) {
                kill(process);
                throw failure;
            }
        }

        private static String quote(String value) { return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""; }

        @Override public void close() throws InterruptedException {
            transport.close();
            kill(process);
        }

        private static void kill(Process process) throws InterruptedException {
            process.destroy();
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                if (!process.waitFor(5, TimeUnit.SECONDS)) throw new IllegalStateException("Child JVM did not exit");
            }
        }
    }
}
