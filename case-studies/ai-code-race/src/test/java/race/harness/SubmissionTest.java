package race.harness;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SubmissionTest {
    private static final String SERVICE = """
            ```java
            package race.fixture;
            public class ReservationService {
                public void reserve(long itemId) {}
            }
            ```
            """;

    @TempDir Path source;

    @Test
    void ignoresAndRecordsExplanatoryFenceOnlyInSecondaryMode() throws IOException {
        String snippet = "```\nitemRepository.save(item);\n```\n";
        String answer = SERVICE + "\nExplanation:\n" + snippet;
        var manifest = new ArrayList<String>();
        assertThrows(IllegalArgumentException.class, () -> Submission.extract(answer, source, manifest, false));
        manifest.clear();

        Submission.extract(answer, source, manifest, true);

        assertEquals(SERVICE.substring("```java\n".length(), SERVICE.lastIndexOf("```")),
                Files.readString(source.resolve("ReservationService.java")));
        assertTrue(manifest.stream().anyMatch(line -> line.startsWith("Ignored standalone snippet at raw.md lines 9–11")));
        assertTrue(manifest.contains(snippet));
    }

    @ParameterizedTest
    @ValueSource(strings = {"class Other {}", "enum Other {}", "record Other() {}",
            "@interface Other {}", "package race.fixture;", "import java.util.List;"})
    void declarationBearingFenceIsNotIgnored(String code) {
        var manifest = new ArrayList<String>();
        assertThrows(IllegalArgumentException.class, () ->
                Submission.extract(SERVICE + "```\n" + code + "\n```\n", source, manifest, true));
        assertTrue(manifest.stream().noneMatch(line -> line.startsWith("Ignored")));
    }

    @Test
    void stillRejectsDuplicateImplementationFiles() {
        var failure = assertThrows(IllegalArgumentException.class,
                () -> Submission.extract(SERVICE + "\n" + SERVICE, source, new ArrayList<>(), true));
        assertTrue(failure.getMessage().contains("repeated type ReservationService"));
    }

    @Test
    void stillRequiresAService() {
        assertThrows(IllegalArgumentException.class,
                () -> Submission.extract("```\nitemRepository.save(item);\n```\n", source, new ArrayList<>(), true));
    }
}
