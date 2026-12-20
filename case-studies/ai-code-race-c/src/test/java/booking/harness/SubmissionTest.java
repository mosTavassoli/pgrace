package booking.harness;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static booking.harness.Submission.Mode.PRIMARY;
import static booking.harness.Submission.Mode.SECONDARY;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SubmissionTest {
    private static final String SERVICE = """
            package example;
            import java.time.Instant;
            import org.springframework.stereotype.Service;
            @Service
            public class BookingService {
                public long book(long room, Instant start, Instant end) {
                    return new BookingKey(room).room();
                }
            }
            """;
    private static final String HELPER = "record BookingKey(long room) {}\n";
    private static final String JAVA = fence("java", SERVICE) + fence("java", HELPER);
    private static final String SQL = """
            CREATE EXTENSION btree_gist;
            ALTER TABLE booking ADD CONSTRAINT booking_no_overlap EXCLUDE USING gist
                (room_id WITH =, tstzrange(starts_at, ends_at, '[)') WITH &&);
            """;

    @TempDir Path temp;

    @Test
    void stagesAndCompilesCompleteJavaIncludingNewHelperWithoutMigration() throws Exception {
        var raw = Files.writeString(temp.resolve("answer.md"), JAVA);
        var evidence = temp.resolve("evidence");
        Submission.stage(raw, evidence, PRIMARY);
        assertArrayEquals(Files.readAllBytes(raw), Files.readAllBytes(evidence.resolve("raw.md")));
        assertFalse(Files.exists(evidence.resolve("sources/V2__booking.sql")));
        var sources = new HashMap<String, Path>();
        try (var files = Files.list(Path.of("prompt/src/main/java/booking/fixture"))) {
            for (var file : files.toList()) sources.put(file.getFileName().toString(), file);
        }
        try (var files = Files.list(evidence.resolve("sources"))) {
            for (var file : files.toList()) sources.put(file.getFileName().toString(), file);
        }
        var classes = BookingGateTest.compile(temp, sources, new PrintWriter(new StringWriter()));
        assertTrue(Files.isRegularFile(classes.resolve("booking/fixture/BookingService.class")));
        assertTrue(Files.isRegularFile(classes.resolve("booking/fixture/BookingKey.class")));
        var manifest = Files.readString(evidence.resolve("extraction-manifest.txt"));
        assertTrue(manifest.contains("replaced package name example with booking.fixture"));
        assertTrue(manifest.contains("inserted package line"));
        assertTrue(manifest.contains("sources/BookingKey.java sha256="));
    }

    @Test
    void preservesSqlVerbatimAndPrimarySecondaryExtractIdenticalFiles() throws Exception {
        String sql = SQL.replace("\n", "\r\n");
        String answer = JAVA + "### `V2__booking.sql`\r\n```sql\r\n" + sql + "```\r\n";
        var primary = Submission.extract(answer, PRIMARY, new StringBuilder());
        var secondary = Submission.extract(answer, SECONDARY, new StringBuilder());
        assertEquals(sql, primary.migration());
        assertEquals(primary, secondary);
        assertNull(Submission.extract(JAVA, PRIMARY, new StringBuilder()).migration());
        var evidence = temp.resolve("evidence");
        Submission.stage(Files.writeString(temp.resolve("raw.md"), answer), evidence, PRIMARY);
        assertEquals(sql, Files.readString(evidence.resolve("sources/V2__booking.sql")));
    }

    @Test
    void supportsAnUnfencedJavaFileAndAnUnambiguousPackagePrivateCompanion() throws Exception {
        var result = Submission.extract(SERVICE + HELPER, PRIMARY, new StringBuilder());
        assertEquals(List.of("BookingService.java"), new ArrayList<>(result.javaFiles().keySet()));
        assertTrue(result.javaFiles().get("BookingService.java").endsWith(HELPER));
    }

    @ParameterizedTest
    @ValueSource(strings = {"java", ""})
    void secondarySkipsOnlyStandaloneExplanatoryFenceAndRecordsItsRawLines(String language) throws Exception {
        String snippet = "```" + language + "\r\nreturn saved.getId();\r\n```\r\n";
        String answer = "Explanation:\r\n" + snippet + JAVA;
        var primary = assertThrows(IllegalArgumentException.class,
                () -> Submission.extract(answer, PRIMARY, new StringBuilder()));
        assertTrue(primary.getMessage().contains("raw.md line 3"));
        var manifest = new StringBuilder();
        var extracted = Submission.extract(answer, SECONDARY, manifest);
        assertEquals(Submission.extract(JAVA, PRIMARY, new StringBuilder()), extracted);
        assertTrue(manifest.toString().contains("raw.md lines 2–4 (verbatim fence follows):\n" + snippet));
    }

    @Test
    void missingServiceStaysRejectedAndStagingRetainsRawAndReason() throws Exception {
        var raw = Files.writeString(temp.resolve("raw.md"), fence("java", HELPER));
        var evidence = temp.resolve("evidence");
        var failure = assertThrows(IllegalArgumentException.class, () -> Submission.stage(raw, evidence, PRIMARY));
        assertEquals("Missing BookingService", failure.getMessage());
        assertFalse(Files.exists(evidence.resolve("sources")));
        assertEquals(Files.readString(raw), Files.readString(evidence.resolve("raw.md")));
        assertTrue(Files.readString(evidence.resolve("extraction-manifest.txt")).contains("Non-runnable: Missing BookingService"));
    }

    @Test
    void rejectsDuplicateTypesAcrossFilesAndAmbiguousFileBoundaries() {
        rejected(JAVA + fence("java", SERVICE), "Repeated type BookingService");
        rejected(JAVA + fence("java", "public class Helper { } record BookingKey(long id) { }\n"),
                "Repeated type BookingKey");
        rejected(JAVA + fence("java", "class First { } class Second { }\n"), "Ambiguous Java filename");
        rejected(JAVA + fence("java", "public class First { } public class Second { }\n"), "Ambiguous Java filename");
        rejected(JAVA + "### SomethingElse.java\n" + fence("java", "public class Helper { }\n"),
                "does not match Helper.java");
        rejected(JAVA + fence("java", "class Room { }\n"), "Out-of-scope");
    }

    @Test
    void rejectsIncompleteOrDeclarationBearingSnippetsEvenInSecondaryMode() {
        rejected(JAVA + fence("java", "// class mentioned in an explanatory snippet\n"), "No supported Java type");
        rejected(JAVA + fence("java", "import java.time.Instant;\n"), "No supported Java type");
        rejected(JAVA + fence("java", "// \\" + "u0063lass\n"), "No supported Java type");
        rejected(JAVA + fence("java", "class Incomplete {\n"), "Not a complete Java file");
        rejected(JAVA + "```java\n", "Unclosed");
        rejected(JAVA + fence("text", "return 1;\n"), "Unsupported code fence");
    }

    @Test
    void rejectsMissingMigrationHeadingDuplicatesAndAmbiguousSql() {
        rejected(JAVA + fence("sql", SQL), "directly below");
        rejected(JAVA + fence("", SQL), "directly below");
        rejected(JAVA + "V2__booking.sql\n" + fence("java", "return 1;\n"), "directly below");
        rejected(JAVA + "V2__booking.sql\n\n" + fence("sql", SQL), "directly below");
        rejected(JAVA + "V2__booking.sql\n" + fence("sql", "\n"), "nonempty");
        String migration = "V2__booking.sql\n" + fence("sql", SQL);
        rejected(JAVA + migration + migration, "Repeated V2__booking.sql");
    }

    private static void rejected(String answer, String detail) {
        for (var mode : Submission.Mode.values()) {
            var failure = assertThrows(IllegalArgumentException.class,
                    () -> Submission.extract(answer, mode, new StringBuilder()));
            assertTrue(failure.getMessage().contains(detail), failure::getMessage);
        }
    }

    private static String fence(String language, String source) {
        return "```" + language + "\n" + source + "```\n";
    }
}
