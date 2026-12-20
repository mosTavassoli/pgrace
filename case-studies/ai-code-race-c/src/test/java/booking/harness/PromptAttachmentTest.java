package booking.harness;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PromptAttachmentTest {
    private static final Path PROMPT = Path.of("prompt");

    @Test
    void includesOnlyTheExactRequestAndSkeleton() throws Exception {
        var attachment = new String(PromptAttachment.build(PROMPT), StandardCharsets.UTF_8);
        var request = Files.readString(PROMPT.resolve("REQUEST.txt")).replace("\r\n", "\n").stripTrailing();
        assertTrue(attachment.startsWith(request + "\n"));
        var files = Pattern.compile("(?ms)^### `([^`]+)`\\n\\n```\\w+\\n(.*?)^```\\n")
                .matcher(attachment).results().collect(Collectors.toMap(m -> m.group(1), m -> m.group(2)));
        assertEquals(Set.of("src/main/resources/schema.sql", "src/main/resources/application.properties", "pom.xml"),
                files.keySet().stream().filter(path -> !path.endsWith(".java")).collect(Collectors.toSet()));
        assertEquals(Set.of("BookingService.java", "Room.java", "Booking.java", "RoomRepository.java",
                        "BookingRepository.java", "InvalidInterval.java", "RoomNotFound.java", "RoomUnavailable.java"),
                files.keySet().stream().filter(path -> path.endsWith(".java"))
                        .map(path -> {
                            assertTrue(path.startsWith("src/main/java/booking/fixture/"));
                            return path.substring("src/main/java/booking/fixture/".length());
                        }).collect(Collectors.toSet()));
        for (var file : files.entrySet()) {
            var content = Files.readString(PROMPT.resolve(file.getKey())).replace("\r\n", "\n");
            assertEquals(content.endsWith("\n") ? content : content + '\n', file.getValue(), file.getKey());
        }
    }

    @Test
    void buildsIdenticalBytesFromCrlfAndIgnoresUnlistedFiles(@TempDir Path temp) throws Exception {
        try (var files = Files.walk(PROMPT)) {
            for (var source : files.filter(Files::isRegularFile).toList()) {
                var copy = temp.resolve(PROMPT.relativize(source));
                Files.createDirectories(copy.getParent());
                Files.writeString(copy, Files.readString(source).replace("\r\n", "\n").replace("\n", "\r\n"));
            }
        }
        Files.writeString(temp.resolve("CONTROL.txt"), "not part of the skeleton");
        assertArrayEquals(PromptAttachment.build(PROMPT), PromptAttachment.build(temp));
        Files.delete(temp.resolve("pom.xml"));
        assertThrows(IOException.class, () -> PromptAttachment.build(temp));
    }

    @Test
    void writesUtf8WithoutOverwritingAnExistingBundle(@TempDir Path temp) throws Exception {
        var output = temp.resolve("PROMPT.txt");
        PromptAttachment.main(new String[]{output.toString()});
        assertArrayEquals(PromptAttachment.build(PROMPT), Files.readAllBytes(output));
        assertFalse(Files.readString(output).contains("\r"));
        assertThrows(FileAlreadyExistsException.class, () -> PromptAttachment.main(new String[]{output.toString()}));
    }
}
