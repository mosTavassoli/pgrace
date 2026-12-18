package booking.harness;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.WRITE;

/** Builds the single Arm C attachment from the request and its allowlisted skeleton files. */
final class PromptAttachment {
    private static final String JAVA = "src/main/java/booking/fixture/";
    private record FilePart(String path, String language) {}
    private static final List<FilePart> SKELETON = List.of(
            new FilePart(JAVA + "BookingService.java", "java"),
            new FilePart(JAVA + "Room.java", "java"),
            new FilePart(JAVA + "Booking.java", "java"),
            new FilePart(JAVA + "RoomRepository.java", "java"),
            new FilePart(JAVA + "BookingRepository.java", "java"),
            new FilePart(JAVA + "InvalidInterval.java", "java"),
            new FilePart(JAVA + "RoomNotFound.java", "java"),
            new FilePart(JAVA + "RoomUnavailable.java", "java"),
            new FilePart("src/main/resources/schema.sql", "sql"),
            new FilePart("src/main/resources/application.properties", "properties"),
            new FilePart("pom.xml", "xml"));

    public static void main(String[] args) throws IOException {
        if (args.length != 1) {
            throw new IllegalArgumentException("Usage: java booking.harness.PromptAttachment <new PROMPT.txt>");
        }
        var output = Path.of(args[0]);
        var content = build(Path.of("prompt"));
        Files.write(output, content, CREATE_NEW, WRITE);
        System.out.println(sha256(content) + "  " + output.getFileName());
    }

    static byte[] build(Path prompt) throws IOException {
        var result = new StringBuilder(readLf(prompt.resolve("REQUEST.txt")));
        result.append('\n');
        for (var part : SKELETON) {
            var source = readLf(prompt.resolve(part.path()));
            if (source.lines().anyMatch(line -> line.stripLeading().startsWith("```"))) {
                throw new IOException("Unexpected Markdown fence in " + part.path());
            }
            result.append("\n### `").append(part.path()).append("`\n\n```").append(part.language())
                    .append('\n').append(source).append("```\n");
        }
        return result.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String readLf(Path path) throws IOException {
        var text = Files.readString(path, StandardCharsets.UTF_8).replace("\r\n", "\n");
        if (text.isBlank() || text.startsWith("\uFEFF") || text.contains("\r")) {
            throw new IOException("Expected non-empty UTF-8 text with LF or CRLF: " + path);
        }
        return text.endsWith("\n") ? text : text + '\n';
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException failure) {
            throw new AssertionError("Java must provide SHA-256", failure);
        }
    }

    private PromptAttachment() {}
}
