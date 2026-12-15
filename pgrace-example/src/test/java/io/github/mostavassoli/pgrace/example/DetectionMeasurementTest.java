package io.github.mostavassoli.pgrace.example;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class DetectionMeasurementTest {
    @TempDir
    Path directory;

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
