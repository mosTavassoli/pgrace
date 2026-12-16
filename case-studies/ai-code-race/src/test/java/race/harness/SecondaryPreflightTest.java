package race.harness;

import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.tools.ToolProvider;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Opt-in extraction and compiler check only; never loads a sample class or starts a DB. */
@EnabledIfSystemProperty(named = "secondaryPreflight", matches = ".+")
class SecondaryPreflightTest {
    @TempDir Path temp;

    @Test
    void preservesAcceptedImplementationsAndCompilesSecondaryCandidates() throws Exception {
        Path project = Path.of("").toAbsolutePath();
        Path results = project.resolve("../../results").normalize();
        Path armARuns = results.resolve("ai-code-race/samples");
        Path armBPrimary = results.resolve("ai-code-race-b/preflight");
        Path armBRaw = Path.of(System.getProperty("armBRaw"));
        Path evidence = Path.of(System.getProperty("secondaryPreflight"));
        var report = new ArrayList<String>();
        report.add("Arm  Slot        Primary versus secondary");
        for (String arm : List.of("A", "B")) {
            for (int i = 1; i <= 5; i++) {
                for (String assistant : List.of("claude", "chatgpt")) {
                    String slot = assistant + "-0" + i;
                    Path existing = (arm.equals("A") ? armARuns : armBPrimary).resolve(slot);
                    Path raw = (arm.equals("A") ? existing : armBRaw.resolve(slot)).resolve("raw.md");
                    boolean candidate = arm.equals("B") && List.of("chatgpt-02", "chatgpt-03").contains(slot);
                    Path output = Files.createDirectories(evidence.resolve(arm).resolve(slot));
                    Path primary = Files.createDirectories(temp.resolve(arm).resolve(slot).resolve("primary"));
                    Path secondary = Files.createDirectories(temp.resolve(arm).resolve(slot).resolve("secondary"));
                    var primaryManifest = new ArrayList<String>();
                    var secondaryManifest = new ArrayList<String>();
                    String answer = Files.readString(raw);
                    if (candidate) {
                        var failure = assertThrows(IllegalArgumentException.class,
                                () -> Submission.extract(answer, primary, primaryManifest, false));
                        primaryManifest.add("Non-runnable: " + failure.getMessage());
                        assertTrue(failure.getMessage().contains("No supported Java type"), slot);
                    } else {
                        Submission.extract(answer, primary, primaryManifest, false);
                    }
                    Submission.extract(answer, secondary, secondaryManifest, true);
                    Files.write(output.resolve("primary-manifest.txt"), primaryManifest);
                    Files.write(output.resolve("secondary-manifest.txt"), secondaryManifest);
                    var names = fileNames(secondary);
                    assertEquals(List.of("ItemRepository.java", "ReservationService.java"), names, slot);
                    if (candidate) {
                        assertEquals(1, secondaryManifest.stream().filter(s -> s.startsWith("Ignored standalone")).count());
                        for (String file : names) Files.copy(secondary.resolve(file), output.resolve(file));
                        compile(project, secondary, output, primary.getParent());
                        report.add(arm + "    " + slot + "  primary rejected; secondary compiled");
                    } else {
                        assertEquals(fileNames(primary), names, slot);
                        Path recorded = arm.equals("A") ? existing.resolve("sources") : existing;
                        for (String file : names) {
                            assertEquals(-1L, Files.mismatch(primary.resolve(file), secondary.resolve(file)), slot + "/" + file);
                            assertEquals(-1L, Files.mismatch(recorded.resolve(file), secondary.resolve(file)), slot + "/" + file);
                        }
                        report.add(arm + "    " + slot + "  2 files byte-identical to primary and recorded outputs");
                    }
                }
            }
        }
        Files.write(evidence.resolve("comparison.txt"), report);
    }

    private static List<String> fileNames(Path source) throws Exception {
        try (var files = Files.list(source)) {
            return files.map(p -> p.getFileName().toString()).sorted().toList();
        }
    }

    private static void compile(Path project, Path secondary, Path evidence, Path work) throws Exception {
        Path files = Files.createDirectory(work.resolve("compile"));
        try (var fixture = Files.list(project.resolve("prompt/src/main/java/race/fixture"))) {
            for (Path seed : fixture.toList()) Files.copy(seed, files.resolve(seed.getFileName()));
        }
        for (String file : fileNames(secondary)) {
            Files.copy(secondary.resolve(file), files.resolve(file), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        var sources = new ArrayList<Path>();
        for (String file : fileNames(files)) sources.add(files.resolve(file));
        Path classes = Files.createDirectory(work.resolve("classes"));
        var compiler = ToolProvider.getSystemJavaCompiler();
        var diagnostics = new StringWriter();
        boolean ok;
        try (var manager = compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8)) {
            var options = List.of("--release", "21", "-proc:none", "-d", classes.toString(), "-classpath",
                    System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")));
            ok = compiler.getTask(diagnostics, manager, null, options, null,
                    manager.getJavaFileObjectsFromPaths(sources)).call();
        }
        Files.writeString(evidence.resolve("compile.log"), "javac --release 21 -proc:none; no classes loaded\n"
                + diagnostics + (ok ? "Compile-only: PASS\n" : "Compile-only: FAIL\n"));
        assertTrue(ok, diagnostics::toString);
    }
}
