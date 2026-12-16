package race.harness;

import java.io.PrintWriter;
import java.lang.reflect.InvocationTargetException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import javax.sql.DataSource;
import javax.tools.ToolProvider;

import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import io.github.mostavassoli.pgrace.PgRace;
import io.github.mostavassoli.pgrace.RaceReport.Outcome;
import io.github.mostavassoli.pgrace.ThrowingRunnable;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.PersistenceException;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.dao.DataAccessException;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.TransactionException;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.WRITE;

class ReservationRaceTest {
    private static final int TRIALS = 100;
    private static final int WORKERS = 20;
    private static final String IMAGE = "postgres:17.9-bookworm@sha256:"
            + "47f917f7409eacd22fc5dfb1dee634e1b55cf0c01d1a7eb701be2227a03e0641";
    private static final String RESET = "DELETE FROM reservation; DELETE FROM item; INSERT INTO item VALUES (1, 1)";
    private static final String STOCK_OK = "SELECT EXISTS (SELECT 1 FROM item WHERE id = 1 AND stock = 0)";
    private static final String RESERVATIONS_OK = "SELECT count(*) = 1 AND count(*) FILTER (WHERE item_id = 1) = 1 FROM reservation";

    @Test
    void selectedImplementation() throws Throwable {
        var slot = System.getProperty("sample", "");
        Path project = Path.of("").toAbsolutePath();
        Path evidence = evidenceDirectory(project, slot, Boolean.getBoolean("reviewedOffline"),
                System.getenv("TESTCONTAINERS_RYUK_DISABLED"));
        Path work = Files.createTempDirectory(project.resolve("target"), "study-");
        Files.createDirectories(evidence);
        try (var log = new PrintWriter(Files.newBufferedWriter(evidence.resolve("raw.log"), CREATE_NEW, WRITE), true)) {
            try {
                log.printf("slot=%s utc=%s java=%s os=%s/%s cpus=%d%n", slot, Instant.now(),
                        System.getProperty("java.runtime.version"), System.getProperty("os.name"),
                        System.getProperty("os.arch"), Runtime.getRuntime().availableProcessors());
                var sources = Submission.stage(project, slot, work, evidence);
                var classes = compile(project, work, sources, log);
                execute(slot, classes, log);
            } catch (Throwable failure) {
                log.println("Stopped: " + failure);
                failure.printStackTrace(log);
                throw failure;
            }
        }
    }

    static Path evidenceDirectory(Path project, String slot, boolean reviewedOffline, String ryukDisabled) {
        if (!slot.matches("controls/(unsafe|atomic)|samples(?:-b)?/(claude|chatgpt)-0[1-5]")) {
            throw new IllegalArgumentException("Select one fixed slot with -Dsample=controls/unsafe (or another slot)");
        }
        if (!slot.startsWith("controls/") && (!reviewedOffline || !"true".equals(ryukDisabled)
                || !Files.isRegularFile(project.resolve(slot).resolve("review.md")))) {
            throw new IllegalStateException("Samples require review.md, -DreviewedOffline=true and Ryuk disabled in an offline VM");
        }
        Path results = project.resolve("../../results").normalize();
        if (slot.startsWith("samples-b/")) {
            return results.resolve("ai-code-race-b").resolve(slot.substring("samples-b/".length()));
        }
        return results.resolve("ai-code-race").resolve(slot);
    }

    private static Path compile(Path project, Path work, List<Path> sources, PrintWriter log) throws Exception {
        var classes = Files.createDirectory(work.resolve("classes"));
        var resources = project.resolve("prompt/src/main/resources");
        Files.copy(resources.resolve("application.properties"), classes.resolve("application.properties"));
        Files.copy(resources.resolve("schema.sql"), classes.resolve("schema.sql"));
        var compiler = ToolProvider.getSystemJavaCompiler();
        try (var manager = compiler.getStandardFileManager(null, null, java.nio.charset.StandardCharsets.UTF_8)) {
            var options = List.of("--release", "21", "-proc:none", "-d", classes.toString(), "-classpath",
                    System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")));
            var compiled = compiler.getTask(log, manager, null, options, null,
                    manager.getJavaFileObjectsFromPaths(sources)).call();
            if (!compiled) throw new IllegalStateException("Non-runnable: compilation failed; no repairs applied");
        }
        return classes;
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @EntityScan("race.fixture")
    @EnableJpaRepositories("race.fixture")
    @ComponentScan("race.fixture")
    static class Fixture {}

    private static void execute(String slot, Path classes, PrintWriter log) throws Throwable {
        var port = new ExposedPort(5432);
        var image = DockerImageName.parse(IMAGE).asCompatibleSubstituteFor("postgres");
        var thread = Thread.currentThread();
        var originalLoader = thread.getContextClassLoader();
        try (var loader = new URLClassLoader(new URL[] { classes.toUri().toURL() }, originalLoader);
             var postgres = new PostgreSQLContainer(image).withCreateContainerCmdModifier(cmd ->
                     cmd.getHostConfig().withPortBindings(new PortBinding(Ports.Binding.bindIp("127.0.0.1"), port)))) {
            thread.setContextClassLoader(loader);
            postgres.start();
            var bindings = postgres.getContainerInfo().getNetworkSettings().getPorts().getBindings().get(port);
            if (bindings == null || bindings.length != 1 || !"127.0.0.1".equals(bindings[0].getHostIp())) {
                throw new IllegalStateException("PostgreSQL must be published on loopback only");
            }
            log.printf("container=%s image=%s imageId=%s port=%d%n", postgres.getContainerId(), IMAGE,
                    postgres.getContainerInfo().getImageId(), postgres.getMappedPort(5432));
            try (var context = new SpringApplicationBuilder(Fixture.class)
                    .resourceLoader(new DefaultResourceLoader(loader))
                    .run("--spring.datasource.url=" + postgres.getJdbcUrl(),
                         "--spring.datasource.username=" + postgres.getUsername(),
                         "--spring.datasource.password=" + postgres.getPassword())) {
                var type = loader.loadClass("race.fixture.ReservationService");
                var soldOut = loader.loadClass("race.fixture.SoldOutException").asSubclass(Throwable.class);
                var reserve = type.getMethod("reserve", long.class);
                if (reserve.getReturnType() != void.class) throw new IllegalStateException("reserve must return void");
                var service = context.getBean(type);
                var ds = context.getBean(DataSource.class);
                var sql = new JdbcTemplate(ds);
                log.printf("postgres=%s defaultIsolation=%s service=%s pool=%d%n",
                        sql.queryForObject("show server_version", String.class),
                        sql.queryForObject("show transaction_isolation", String.class), service.getClass().getName(),
                        context.getBean(com.zaxxer.hikari.HikariDataSource.class).getMaximumPoolSize());
                if (!"read committed".equals(sql.queryForObject("show transaction_isolation", String.class))
                        || context.getBean(com.zaxxer.hikari.HikariDataSource.class).getMaximumPoolSize() != 24) {
                    throw new IllegalStateException("Unexpected fixture isolation or pool size");
                }
                Launcher launch = itemId -> {
                    try {
                        reserve.invoke(service, itemId);
                    } catch (InvocationTargetException wrapped) {
                        throw wrapped.getCause(); // Remove only the harness's reflection wrapper.
                    }
                };
                boolean smokeOk = smoke(sql, launch, soldOut, log);
                if (slot.startsWith("controls/") && !smokeOk) throw new AssertionError("Control failed smoke");
                measure(slot, ds, sql, () -> launch.reserve(1), soldOut, smokeOk, log);
            }
        } finally {
            thread.setContextClassLoader(originalLoader);
        }
    }

    @FunctionalInterface
    private interface Launcher {
        void reserve(long itemId) throws Throwable;
    }

    private record State(Integer stock, long items, long reservations, long forItem) {}

    private static State state(JdbcTemplate sql) {
        return sql.queryForObject("""
                SELECT (SELECT stock FROM item WHERE id = 1) AS stock,
                       (SELECT count(*) FROM item) AS items, count(*) AS total,
                       count(*) FILTER (WHERE item_id = 1) AS for_item FROM reservation
                """, (row, n) -> new State(row.getObject("stock", Integer.class),
                        row.getLong("items"), row.getLong("total"), row.getLong("for_item")));
    }

    private static boolean smoke(JdbcTemplate sql, Launcher launch, Class<? extends Throwable> soldOut,
                                 PrintWriter log) throws Throwable {
        boolean all = true;
        for (int stock : new int[] {1, 0, -1}) {
            sql.update("DELETE FROM reservation");
            sql.update("DELETE FROM item");
            if (stock >= 0) sql.update("INSERT INTO item VALUES (1, ?)", stock);
            Throwable thrown = null;
            try {
                launch.reserve(1);
            } catch (Throwable problem) {
                thrown = problem;
            }
            var seen = state(sql);
            boolean missingRejection = stock < 0 && isMissingItemFailure(thrown);
            boolean domainRejection = soldOut.isInstance(thrown) && !databaseFailure(thrown);
            boolean matched = switch (stock) {
                case 1 -> thrown == null && seen.equals(new State(0, 1, 1, 1));
                case 0 -> domainRejection && seen.equals(new State(0, 1, 0, 0));
                default -> missingRejection && seen.equals(new State(null, 0, 0, 0));
            };
            log.printf("smoke %s: %s %s call=%s%n", stock < 0 ? "missing" : "stock=" + stock,
                    matched ? "PASS" : "MISMATCH", seen, thrown == null ? "normal return" : thrown);
            if (thrown != null && !domainRejection && !missingRejection) throw thrown;
            all &= matched;
        }
        return all;
    }

    static boolean isMissingItemFailure(Throwable problem) {
        if (!(problem instanceof Exception)) return false;
        // The service may use this exception for an absent item, but its causes still matter.
        var first = problem instanceof EntityNotFoundException ? problem.getCause() : problem;
        for (var cause = first; cause != null; cause = cause.getCause()) {
            if (isDatabaseFailure(cause) || cause instanceof TransactionException || cause instanceof Error) return false;
        }
        return true;
    }

    private static boolean databaseFailure(Throwable problem) {
        for (var cause = problem; cause != null; cause = cause.getCause()) {
            if (isDatabaseFailure(cause)) return true;
        }
        return false;
    }

    private static boolean isDatabaseFailure(Throwable cause) {
        return cause instanceof SQLException || cause instanceof DataAccessException || cause instanceof PersistenceException;
    }

    private static void measure(String slot, DataSource ds, JdbcTemplate sql, ThrowingRunnable operation,
                                Class<? extends Throwable> soldOut, boolean smokeOk, PrintWriter log) {
        var totals = new EnumMap<Outcome, Integer>(Outcome.class);
        for (var outcome : Outcome.values()) totals.put(outcome, 0);
        int completed = 0, violations = 0, integrity = 0, oversold = 0, multiReturn = 0, api = 0, errors = 0;
        int serialization = 0, deadlock = 0, returnMismatch = 0;
        boolean aborted = false;
        try {
            for (int trial = 1; trial <= TRIALS; trial++) {
                var failures = new ConcurrentLinkedQueue<Throwable>();
                log.println("Trial " + trial);
                var result = PgRace.on(ds).reset(RESET).race(WORKERS, () -> {
                    try {
                        operation.run();
                    } catch (Throwable failure) {
                        failures.add(failure);
                        throw failure;
                    }
                }).expectSuccesses(1).rejectsWith(soldOut)
                        .invariant("stock = 0", STOCK_OK).invariant("exactly one reservation", RESERVATIONS_OK)
                        .trials(1).trialTimeout(Duration.ofSeconds(30)).run().trials().getFirst();
                completed++;
                result.counts().forEach((outcome, count) -> totals.merge(outcome, count, Integer::sum));
                log.println(result);
                for (var failure : failures) {
                    var chain = new ArrayList<String>();
                    String conflict = null;
                    for (var cause = failure; cause != null; cause = cause.getCause()) {
                        chain.add(cause.getClass().getName());
                        if (cause instanceof SQLException jdbc) {
                            var state = jdbc.getSQLState();
                            chain.add("SQLSTATE=" + state);
                            if (conflict == null && ("40001".equals(state) || "40P01".equals(state))) conflict = state;
                        }
                    }
                    if ("40001".equals(conflict)) serialization++;
                    if ("40P01".equals(conflict)) deadlock++;
                    log.println(String.join(" -> ", chain));
                }
                if (result.violated()) violations++;
                if (result.status() == io.github.mostavassoli.pgrace.RaceReport.TrialStatus.ERROR) errors++;
                int successes = result.counts().get(Outcome.SUCCESS);
                if (successes > 1) multiReturn++;
                if (successes != 1) returnMismatch++;
                if (successes != 1 || result.counts().get(Outcome.REJECTED) != WORKERS - 1) api++;
                // This independent snapshot also runs on trials pgrace labels ERROR.
                var seen = state(sql);
                log.println("Committed " + seen);
                if (!Integer.valueOf(0).equals(seen.stock()) || seen.reservations() != 1 || seen.forItem() != 1) integrity++;
                if (seen.forItem() > 1) oversold++;
            }
        } catch (RuntimeException | Error failure) {
            aborted = true;
            throw failure;
        } finally {
            log.printf("Summary completed=%d/%d %s pgraceViolated=%d dbMismatch=%d oversold=%d "
                            + "multiReturn=%d apiMismatch=%d trialErrors=%d SQLSTATE_40001=%d SQLSTATE_40P01=%d "
                            + "smokePassed=%s aborted=%s%n",
                    completed, TRIALS, totals, violations, integrity, oversold, multiReturn, api, errors,
                    serialization, deadlock, smokeOk, aborted);
            log.println(!smokeOk || integrity > 0 || returnMismatch > 0 || violations > 0
                    ? "Classification: unsafe evidence (see separate database and API counts)"
                    : aborted || completed != TRIALS || errors > 0
                    ? "Classification: errors / did not run" : "Classification: no violation observed");
        }
        if (slot.startsWith("controls/") && (errors != 0 || completed != TRIALS
                || (slot.endsWith("/unsafe") ? violations == 0 : violations != 0 || integrity != 0 || api != 0))) {
            throw new AssertionError("Control did not meet the pre-registered acceptance criteria");
        }
    }
}
