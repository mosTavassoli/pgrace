package race.harness;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static race.harness.ReservationRaceTest.evidenceDirectory;

class SampleSlotTest {
    @TempDir Path root;

    @Test
    void routesArmBSeparatelyFromArmAAndControls() throws IOException {
        Path project = root.resolve("case-studies/ai-code-race");
        addReview(project, "samples/claude-01");
        addReview(project, "samples-b/claude-01");
        assertEquals(root.resolve("results/ai-code-race/samples/claude-01"),
                evidenceDirectory(project, "samples/claude-01", true, "true"));
        assertEquals(root.resolve("results/ai-code-race-b/claude-01"),
                evidenceDirectory(project, "samples-b/claude-01", true, "true"));
        assertEquals(root.resolve("results/ai-code-race/controls/unsafe"),
                evidenceDirectory(project, "controls/unsafe", false, null));
    }

    @Test
    void bothSampleArmsRequireReviewAndOfflineFlags() throws IOException {
        Path project = root.resolve("case-studies/ai-code-race");
        for (String slot : new String[] {"samples/chatgpt-05", "samples-b/chatgpt-05"}) {
            assertThrows(IllegalStateException.class, () -> evidenceDirectory(project, slot, true, "true"));
            addReview(project, slot);
            assertThrows(IllegalStateException.class, () -> evidenceDirectory(project, slot, false, "true"));
            assertThrows(IllegalStateException.class, () -> evidenceDirectory(project, slot, true, null));
        }
        assertThrows(IllegalArgumentException.class,
                () -> evidenceDirectory(project, "samples-b/chatgpt-06", true, "true"));
    }

    private static void addReview(Path project, String slot) throws IOException {
        Path directory = Files.createDirectories(project.resolve(slot));
        Files.writeString(directory.resolve("review.md"), "Test-only review");
    }
}
