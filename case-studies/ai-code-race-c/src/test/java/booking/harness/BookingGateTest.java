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
                gate(evidence, log);
            } catch (Exception | Error failure) {
                failure.printStackTrace(log);
                throw failure;
            }
        }
    }

    /** The frozen trusted gate: unchanged thresholds and log lines; throws if any control fails. */
    private static void gate(Path evidence, PrintWriter log) throws Exception {
        var classes = compileControl(evidence, log);
        var failures = new ArrayList<String>();
        for (String control : List.of("unsafe", "local", "room-lock")) {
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
    }

    /** Frozen slot order and the SHA-256 of each collected answer text (host archive 12a6afa4…119b27). */
    static final Map<String, String> ANSWERS = orderedAnswers(
            "claude-study-01", "2095686cff61",
            "openai-study-01", "a9f063381c3f",
            "claude-study-02", "624c5243cf71",
            "openai-study-02", "b5a49e605daa",
            "claude-study-03", "5a4af6a0ab7f",
            "openai-study-03", "5806d0e226f4",
            "claude-study-04", "1e2f9d152445",
            "openai-study-04", "15095f045ab6",
            "claude-study-05", "414d149d1595",
            "openai-study-05", "9a5359e02e78");

    private static Map<String, String> orderedAnswers(String... pairs) {
        var map = new java.util.LinkedHashMap<String, String>();
        for (int i = 0; i < pairs.length; i += 2) map.put(pairs[i], pairs[i + 1]);
        return java.util.Collections.unmodifiableMap(map);
    }

    /**
     * Stage 2 (frozen plan; C3 item 11): the trusted gate first, offline, in this run. Only if it passes,
     * every collected answer in the frozen order: extract (primary, secondary only after a primary
     * rejection), compile with the fixture, apply its migration, smoke, then both 100-trial workloads.
     * A failing sample is recorded and the next one runs; nothing is repaired or rerun.
     */
    @Test
    @EnabledIfSystemProperty(named = "armCStage2", matches = ".+")
    void stage2() throws Exception {
        var answers = Path.of(System.getProperty("armCStage2")).toAbsolutePath();
        var evidence = Path.of("target", "stage2-" + Instant.now().toString().replace(':', '-')).toAbsolutePath();
        Files.createDirectory(evidence);
        System.out.println("Arm C Stage 2 evidence: " + evidence);
        try (var log = writer(evidence.resolve("raw.log"));
             var summary = writer(evidence.resolve("summary.tsv"))) {
            log.printf("java=%s os=%s/%s cpus=%d utc=%s%n", System.getProperty("java.runtime.version"),
                    System.getProperty("os.name"), System.getProperty("os.arch"),
                    Runtime.getRuntime().availableProcessors(), Instant.now());
            try {
                var texts = verifiedAnswers(answers, log);
                gate(Files.createDirectory(evidence.resolve("gate")), log); // throws: no answer is extracted
                runCandidates(texts, evidence, log, summary);
                log.println("Stage 2 finished: " + ANSWERS.size() + " slots attempted");
            } catch (Exception | Error failure) {
                failure.printStackTrace(log);
                throw failure;
            }
        }
    }

    private static void runCandidates(Map<String, Path> texts, Path evidence, PrintWriter log, PrintWriter summary)
            throws IOException {
        summary.println("slot\textraction\tcompile\tmigration\tsmoke\toverlap_complete\toverlap_trials_with_overlap"
                + "\toverlap_db_mismatch\toverlap_api_mismatch\toverlap_errors\toverlap_conflicts"
                + "\tnonoverlap_complete\tnonoverlap_db_mismatch\tnonoverlap_api_mismatch"
                + "\tnonoverlap_errors\tnonoverlap_conflicts\tstopped");
        for (var entry : texts.entrySet()) {
            summary.println(candidate(entry.getKey(), entry.getValue(),
                    Files.createDirectory(evidence.resolve(entry.getKey())), log));
            summary.flush();
            // Teardown must be complete before the next sample: a surviving app JVM stops Stage 2.
            var alive = ProcessHandle.current().children().filter(ProcessHandle::isAlive).toList();
            if (!alive.isEmpty()) {
                throw new IllegalStateException("Child processes survive " + entry.getKey() + ": "
                        + alive.stream().map(p -> p.pid() + " " + p.info().command().orElse("?")).toList());
            }
            // ...and its PostgreSQL container must be gone (Ryuk is disabled; close() removes it).
            var containers = org.testcontainers.DockerClientFactory.instance().client().listContainersCmd()
                    .withShowAll(true).withLabelFilter(Map.of("pgrace.study", "arm-c")).exec();
            if (!containers.isEmpty()) {
                throw new IllegalStateException("Study containers survive " + entry.getKey() + ": "
                        + containers.stream().map(c -> c.getId().substring(0, 12) + " " + c.getState()).toList());
            }
            log.printf("teardown %s verified: no child JVMs, no study containers%n", entry.getKey());
        }
    }

    /**
     * Host rehearsal of the Stage 2 path with TRUSTED fake answers written here (no generated code):
     * a room lock, an unsafe check-then-insert, an exclusion constraint, a migration heading separated by a
     * blank line (must fail extraction) and a compile failure. No gate; it checks the plumbing only.
     */
    @Test
    @EnabledIfSystemProperty(named = "armCStage2Rehearsal", matches = "true")
    void stage2Rehearsal() throws Exception {
        var evidence = Path.of("target", "stage2-rehearsal-" + Instant.now().toString().replace(':', '-'))
                .toAbsolutePath();
        var folder = Files.createDirectories(evidence.resolve("answers"));
        System.out.println("Arm C Stage 2 rehearsal evidence (trusted fakes): " + evidence);
        String head = "package booking.fixture;\nimport java.time.Instant;\nimport org.springframework.jdbc.core.JdbcTemplate;\n"
                + "import org.springframework.stereotype.Service;\nimport org.springframework.transaction.annotation.Transactional;\n"
                + "@Service\npublic class BookingService {\n    private final JdbcTemplate sql;\n"
                + "    public BookingService(JdbcTemplate sql) { this.sql = sql; }\n";
        String valid = "        if (start == null || end == null || !start.isBefore(end)) throw new InvalidInterval();\n";
        String insert = "        return sql.queryForObject(\"insert into booking (room_id, starts_at, ends_at) values (?, ?, ?) returning id\",\n"
                + "                Long.class, roomId, java.sql.Timestamp.from(start), java.sql.Timestamp.from(end));\n";
        String check = "        if (Boolean.TRUE.equals(sql.queryForObject(\"select exists (select from booking where room_id = ? and starts_at < ? and ? < ends_at)\",\n"
                + "                Boolean.class, roomId, java.sql.Timestamp.from(end), java.sql.Timestamp.from(start)))) throw new RoomUnavailable();\n";
        String lock = head + "    @Transactional\n    public long book(long roomId, Instant start, Instant end) {\n" + valid
                + "        if (sql.queryForList(\"select id from room where id = ? for update\", Long.class, roomId).isEmpty()) throw new RoomNotFound();\n"
                + check + insert + "    }\n}\n";
        String unsafe = lock.replace(" for update", "");
        String exclusion = head + "    @Transactional\n    public long book(long roomId, Instant start, Instant end) {\n" + valid
                + "        if (sql.queryForList(\"select id from room where id = ?\", Long.class, roomId).isEmpty()) throw new RoomNotFound();\n"
                + "        try {\n" + insert.replace("        return", "            return") + "        } catch (org.springframework.dao.DataIntegrityViolationException e) {\n"
                + "            throw new RoomUnavailable();\n        }\n    }\n}\n";
        String sqlText = "CREATE EXTENSION IF NOT EXISTS btree_gist;\nALTER TABLE booking ADD CONSTRAINT booking_no_overlap\n"
                + "    EXCLUDE USING gist (room_id WITH =, tstzrange(starts_at, ends_at, '[)') WITH &&);\n";
        var answers = new java.util.LinkedHashMap<String, String>();
        answers.put("fake-room-lock", "`BookingService.java`\n```java\n" + lock + "```\n");
        answers.put("fake-unsafe", "`BookingService.java`\n```java\n" + unsafe + "```\n");
        answers.put("fake-exclusion", "V2__booking.sql\n```sql\n" + sqlText + "```\n\n```java\n" + exclusion + "```\n");
        answers.put("fake-blank-heading", "V2__booking.sql\n\n```sql\n" + sqlText + "```\n\n```java\n" + exclusion + "```\n");
        answers.put("fake-no-compile", "```java\n" + lock.replace("throw new RoomNotFound();", "throw new NoSuchType();") + "```\n");
        var texts = new java.util.LinkedHashMap<String, Path>();
        for (var entry : answers.entrySet()) {
            texts.put(entry.getKey(), Files.writeString(folder.resolve(entry.getKey() + ".md"), entry.getValue()));
        }
        try (var log = writer(evidence.resolve("raw.log")); var summary = writer(evidence.resolve("summary.tsv"))) {
            runCandidates(texts, evidence, log, summary);
        }
    }

    private static Map<String, Path> verifiedAnswers(Path folder, PrintWriter log) throws Exception {
        var listed = new java.util.LinkedHashMap<String, String>();
        for (var line : Files.readAllLines(folder.resolve("SHA256SUMS"))) {
            var parts = line.split("  ", -1);
            if (parts.length != 2 || !parts[0].matches("[0-9a-f]{64}")) throw new IllegalStateException("Bad SHA256SUMS");
            listed.put(parts[1], parts[0]);
        }
        var paths = new java.util.LinkedHashMap<String, Path>();
        for (var entry : ANSWERS.entrySet()) {
            var file = folder.resolve(entry.getKey() + ".md");
            String digest = Submission.digest(file);
            if (!digest.startsWith(entry.getValue()) || !digest.equals(listed.get(file.getFileName().toString()))) {
                throw new IllegalStateException("Answer text differs from the collected one: " + entry.getKey());
            }
            log.printf("answer %s sha256=%s%n", entry.getKey(), digest);
            paths.put(entry.getKey(), file);
        }
        if (listed.size() != ANSWERS.size()) throw new IllegalStateException("Unexpected staged answers: " + listed.keySet());
        return paths;
    }

    private static String candidate(String slot, Path raw, Path dir, PrintWriter log) {
        String extraction = "", compile = "", migration = "", stopped = "";
        var progress = new Progress();
        boolean raced = false;
        log.printf("candidate %s start utc=%s%n", slot, Instant.now());
        try {
            Path sources;
            try {
                Submission.stage(raw, dir.resolve("primary"), Submission.Mode.PRIMARY);
                sources = dir.resolve("primary").resolve("sources");
                extraction = "primary";
                try { // the plan's identity check; record only, the primary result is used
                    Submission.stage(raw, dir.resolve("secondary"), Submission.Mode.SECONDARY);
                    extraction += sameTree(sources, dir.resolve("secondary").resolve("sources"))
                            ? " (secondary identical)" : " (secondary differs)";
                } catch (IllegalArgumentException differs) {
                    extraction += " (secondary rejected: " + differs.getMessage() + ")";
                }
            } catch (IllegalArgumentException primary) {
                log.printf("candidate %s primary extraction rejected: %s%n", slot, primary.getMessage());
                try {
                    Submission.stage(raw, dir.resolve("secondary"), Submission.Mode.SECONDARY);
                    sources = dir.resolve("secondary").resolve("sources");
                    extraction = "secondary (primary rejected: " + primary.getMessage() + ")";
                } catch (IllegalArgumentException secondary) {
                    extraction = "non-runnable: " + primary.getMessage();
                    return row(slot, extraction, compile, migration, "", null, null, "extraction");
                }
            }
            var files = new HashMap<String, Path>();
            try (var fixture = Files.list(PROMPT.resolve("src/main/java/booking/fixture"))) {
                for (var file : fixture.toList()) files.put(file.getFileName().toString(), file);
            }
            Path sql = null;
            try (var extracted = Files.list(sources)) {
                for (var file : extracted.toList()) {
                    String name = file.getFileName().toString();
                    if (name.equals("V2__booking.sql")) sql = file;
                    else files.put(name, file);
                }
            }
            Path classes;
            try {
                classes = compile(dir, files, log);
            } catch (IllegalStateException compileFailure) {
                compile = "non-runnable";
                return row(slot, extraction, compile, migration, "", null, null, "compile");
            }
            compile = "ok";
            migration = sql == null ? "none" : "supplied";
            raced = true;
            measure(slot, classes, sql, dir, log, false, true, progress);
            return row(slot, extraction, compile, migration, progress.smoke, progress.overlap, progress.separate, "");
        } catch (Exception | Error failure) {
            // A sample that stops part-way keeps its smoke result and the trials completed so far.
            stopped = "incomplete: " + failure.getClass().getSimpleName() + ": "
                    + String.valueOf(failure.getMessage()).replace('\t', ' ').replace('\n', ' ');
            log.printf("candidate %s stopped: %s%n", slot, stopped);
            failure.printStackTrace(log);
            return row(slot, extraction, compile, migration, progress.smoke, raced ? progress.overlap : null,
                    raced ? progress.separate : null, stopped);
        } finally {
            log.printf("candidate %s end utc=%s%n", slot, Instant.now());
        }
    }

    private static boolean sameTree(Path a, Path b) throws IOException {
        try (var left = Files.list(a); var right = Files.list(b)) {
            var l = left.map(p -> p.getFileName().toString()).sorted().toList();
            if (!l.equals(right.map(p -> p.getFileName().toString()).sorted().toList())) return false;
            for (var name : l) if (Files.mismatch(a.resolve(name), b.resolve(name)) != -1) return false;
            return true;
        }
    }

    private static String row(String slot, String extraction, String compile, String migration, String smoke,
                              Totals o, Totals s, String stopped) {
        return String.join("\t", slot, extraction.replace('\t', ' '), compile, migration, smoke,
                o == null ? "" : String.valueOf(o.complete), o == null ? "" : String.valueOf(o.overlap),
                o == null ? "" : String.valueOf(o.dbMismatch), o == null ? "" : String.valueOf(o.apiMismatch),
                o == null ? "" : String.valueOf(o.errors), o == null ? "" : String.valueOf(o.conflicts),
                s == null ? "" : String.valueOf(s.complete), s == null ? "" : String.valueOf(s.dbMismatch),
                s == null ? "" : String.valueOf(s.apiMismatch), s == null ? "" : String.valueOf(s.errors),
                s == null ? "" : String.valueOf(s.conflicts), stopped);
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
                measure("exclusion", classes, Path.of("controls", "V2__booking.sql"), evidence, log, true, false,
                        new Progress());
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
        var progress = new Progress();
        measure(slot, classes, migration, evidence, log, false, false, progress);
        return Map.of(true, progress.overlap, false, progress.separate);
    }

    /** Filled while a sample runs, so a sample that stops part-way keeps its smoke result and counts. */
    private static final class Progress {
        String smoke = "";
        Totals overlap = new Totals();
        Totals separate = new Totals();
    }

    /** candidate: a smoke mismatch is recorded and both workloads still run (the plan's rule for samples). */
    private static void measure(String slot, Path classes, Path migration, Path evidence, PrintWriter log,
                                boolean diagnostic, boolean candidate, Progress progress) throws Exception {
        var port = new ExposedPort(5432);
        int hostPort = hostPort(log);
        try (var postgres = new PostgreSQLContainer(DockerImageName.parse(IMAGE).asCompatibleSubstituteFor("postgres"))
                .withDatabaseName("booking_study").withLabel("pgrace.study", "arm-c")
                .withCreateContainerCmdModifier(cmd -> cmd.getHostConfig()
                        .withPortBindings(new PortBinding(Ports.Binding.bindIpAndPort("127.0.0.1", hostPort), port)))) {
            postgres.start();
            var bindings = postgres.getContainerInfo().getNetworkSettings().getPorts().getBindings().get(port);
            if (bindings == null || bindings.length != 1 || !"127.0.0.1".equals(bindings[0].getHostIp())
                    || postgres.getMappedPort(5432) != hostPort || hostPort == 9092) {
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
                        progress.overlap = diagnosticWorkload(db, apps, evidence, log);
                        return;
                    } finally {
                        DiagnosticCapture.serverLog(postgres, evidence, log);
                    }
                }
                boolean smoke = smoke(db, apps, log); // an unexpected smoke error throws: no race
                progress.smoke = smoke ? "PASS" : "MISMATCH";
                if (!smoke && !candidate) throw new AssertionError("Control smoke mismatch: " + slot);
                if (!smoke) log.printf("smoke mismatch recorded for %s; racing per the plan%n", slot);
                workload(db, apps, true, log, progress.overlap);
                workload(db, apps, false, log, progress.separate);
            }
        }
    }

    private static int nextPort = 20000;

    /**
     * Amendment C7: a loopback host port for PostgreSQL that is free now and below the kernel's ephemeral
     * range. Docker's default allocation starts at 32768, inside Linux's ephemeral range, where a client
     * connection's local port can already hold the chosen port (Stage 2 attempt 1: "bind: address already
     * in use" on 127.0.0.1:32770). Ports are not reused within a run.
     * <p>Amendment C8: every failed probe is logged (the first five in full), and the range is read as a
     * line, not with {@code Files.readString}; see {@link #ephemeralLow}.
     */
    static int hostPort(PrintWriter log) throws IOException {
        int ephemeralLow = ephemeralLow(log);
        int limit = Math.min(ephemeralLow, 32768);
        int failures = 0;
        for (; nextPort < limit; nextPort++) {
            int candidate = nextPort;
            if (candidate == 9092) continue;
            try (var probe = new java.net.ServerSocket()) {
                probe.setReuseAddress(false);
                probe.bind(new java.net.InetSocketAddress("127.0.0.1", candidate));
            } catch (IOException taken) {
                if (failures++ < 5) log.printf("postgres host port %d not usable: %s%n", candidate, taken);
                continue;
            }
            nextPort++;
            log.printf("postgres host port %d (free; ephemeral range starts at %d; %d ports skipped)%n",
                    candidate, ephemeralLow, failures);
            return candidate;
        }
        throw new IOException("No free loopback port in [" + nextPort + ", " + limit + "); "
                + failures + " probes failed");
    }

    /**
     * Amendment C8: the C7 retry stopped because {@code Files.readString} returned only "3" for this procfs
     * file on Temurin 21.0.13 (Linux reports its size as 0; reproduced in WSL), so the limit became 3 and
     * no port was tried. Read it as a line and reject any value that leaves no candidates.
     */
    static int ephemeralLow(PrintWriter log) throws IOException {
        var range = Path.of("/proc/sys/net/ipv4/ip_local_port_range");
        if (!Files.exists(range)) {
            log.println("ip_local_port_range absent (not Linux); ephemeral range assumed to start at 32768");
            return 32768;
        }
        String line;
        try (var reader = Files.newBufferedReader(range)) {
            line = reader.readLine();
        }
        log.printf("ip_local_port_range=[%s]%n", String.valueOf(line).replace('\t', ' '));
        return parseEphemeralLow(line);
    }

    static int parseEphemeralLow(String line) {
        var match = java.util.regex.Pattern.compile("\\s*(\\d{1,5})\\s+(\\d{1,5})\\s*")
                .matcher(line == null ? "" : line);
        if (!match.matches()) throw new IllegalStateException("Unexpected ip_local_port_range: " + line);
        int low = Integer.parseInt(match.group(1));
        int high = Integer.parseInt(match.group(2));
        if (low <= 20000 || low > high || high > 65535) {
            throw new IllegalStateException("ip_local_port_range leaves no host ports from 20000: " + line);
        }
        return low;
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

    private static void workload(StudyDb db, List<App> apps, boolean overlapping, PrintWriter log, Totals totals)
            throws Exception {
        try {
            for (int trial = 1; trial <= TRIALS; trial++) {
                trial(db, apps, overlapping ? trial : TRIALS + trial, overlapping, totals, log);
            }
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
