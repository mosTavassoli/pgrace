package io.github.mostavassoli.pgrace.example;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.*;

class DetectionMeasurementTest {
    @TempDir
    Path directory;

    @ParameterizedTest(name = "{0}: {2} violations, {3} error trials, target met = {4}")
    @CsvSource({
            "naive, false, 50, 0, false",
            "naive, false, 51, 0, true",
            "naive, false, 99, 1, false",
            "fixed, true,   0, 0, true",
            "fixed, true,   0, 1, false"
    })
    void scoresMeasurementTarget(String shop, boolean fixed, long violations, long errors, boolean met) {
        assertEquals(met, DetectionMeasurement.meetsTarget(fixed, violations, errors), shop);
    }

    @Test
    void writesEvidenceBeforeRethrowingAnException() throws IOException {
        var output = directory.resolve("new-result.md");
        var problem = new IOException("test failure");
        var thrown = assertThrows(IOException.class, () -> DetectionMeasurement.writeEvidence(output,
                new StringBuilder("Completed trials: 1/100\n"), () -> { throw problem; }));
        assertSame(problem, thrown);
        var evidence = Files.readString(output);
        assertTrue(evidence.contains("Completed trials: 1/100"));
        assertTrue(evidence.contains("Measurement failed: " + problem));
    }

    @Test
    void doesNotOverwriteAnExistingResult() throws IOException {
        var output = directory.resolve("previous-result.md");
        Files.writeString(output, "previous results\n");
        assertThrows(FileAlreadyExistsException.class,
                () -> DetectionMeasurement.writeEvidence(output, new StringBuilder("new results"), () -> {}));
        assertEquals("previous results\n", Files.readString(output));
    }

    @Test
    void writesEvidenceOnInterruptionAndRestoresInterruptFlag() throws IOException {
        var output = directory.resolve("interrupted-result.md");
        try {
            assertThrows(InterruptedException.class, () -> DetectionMeasurement.writeEvidence(output,
                    new StringBuilder(), () -> {
                        Thread.currentThread().interrupt();
                        throw new InterruptedException("interrupted measurement");
                    }));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        assertTrue(Files.readString(output).contains("interrupted measurement"));
    }
}
