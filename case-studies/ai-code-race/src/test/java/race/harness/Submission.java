package race.harness;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

final class Submission {
    private static final String PACKAGE = "race.fixture";
    private static final Path JAVA = Path.of("src/main/java/race/fixture");
    private static final Set<String> EDITABLE =
            Set.of("ReservationService", "ItemRepository", "ReservationRepository");
    private static final Pattern TYPE = Pattern.compile(
            "(?m)^\\h*(?:public\\h+)?(?:final\\h+)?(?:class|interface)\\h+(\\w+)\\b");
    private static final Pattern PACKAGE_LINE = Pattern.compile(
            "(?m)^\\h*package\\h+([\\w.]+)\\h*;\\h*$");
    private static final Pattern FENCE = Pattern.compile(
            "(?m)^(`{3,})(?:java)?\\h*\\R([\\s\\S]*?)^\\1\\h*(?:\\R|\\z)");
    // Conservative: do not skip declaration keywords even in comments or strings,
    // or Unicode escapes that could hide a keyword from this check.
    private static final Pattern DECLARATION_CUE =
            Pattern.compile("\\b(?:class|interface|enum|record|package|import)\\b|\\\\u");

    static List<Path> stage(Path project, String slot, Path work, Path evidence) throws IOException {
        var source = work.resolve(JAVA);
        Files.createDirectories(source);
        try (var files = Files.list(project.resolve("prompt").resolve(JAVA))) {
            for (var file : files.toList()) Files.copy(file, source.resolve(file.getFileName()));
        }

        var manifest = new ArrayList<String>();
        if (slot.startsWith("controls/")) {
            try (var files = Files.list(project.resolve(slot))) {
                for (var file : files.filter(p -> p.toString().endsWith(".java")).sorted().toList()) {
                    Files.copy(file, source.resolve(file.getFileName()), REPLACE_EXISTING);
                    manifest.add(file.getFileName() + ": hand-written control, sha256=" + digest(file));
                }
            }
        } else {
            var raw = project.resolve(slot).resolve("raw.md");
            Files.copy(raw, evidence.resolve("raw.md"));
            for (String file : List.of("metadata.md", "review.md")) {
                Files.copy(project.resolve(slot).resolve(file), evidence.resolve(file));
            }
            manifest.add("raw.md sha256=" + digest(raw));
            try {
                boolean secondary = switch (System.getProperty("extraction", "primary")) {
                    case "primary" -> false;
                    case "secondary" -> true;
                    default -> throw new IllegalArgumentException("extraction must be primary or secondary");
                };
                extract(Files.readString(raw), source, manifest, secondary);
            } catch (IllegalArgumentException rejected) {
                manifest.add("Non-runnable: " + rejected.getMessage());
                Files.write(evidence.resolve("extraction-manifest.txt"), manifest);
                throw rejected;
            }
        }
        Files.write(evidence.resolve("extraction-manifest.txt"), manifest);
        var recorded = evidence.resolve("sources");
        Files.createDirectory(recorded);
        try (var files = Files.list(source)) {
            List<Path> java = files.sorted().toList();
            for (var file : java) Files.copy(file, recorded.resolve(file.getFileName()));
            return java;
        }
    }

    static void extract(String answer, Path source, List<String> manifest, boolean secondary) throws IOException {
        if (secondary) manifest.add("Extraction mode: secondary");
        var blocks = FENCE.matcher(answer);
        Map<String, String> files = new LinkedHashMap<>();
        while (blocks.find()) {
            String code = blocks.group(2);
            if (secondary && !code.isBlank() && !DECLARATION_CUE.matcher(code).find()) {
                int last = blocks.end();
                while (last > blocks.start() && (answer.charAt(last - 1) == '\n' || answer.charAt(last - 1) == '\r')) {
                    last--;
                }
                manifest.add("Ignored standalone snippet at raw.md lines "
                        + line(answer, blocks.start()) + "–" + line(answer, last - 1) + " (verbatim fence follows):");
                manifest.add(blocks.group());
                continue;
            }
            collect(code, line(answer, blocks.start(2)), true, files, manifest);
        }
        // Reject unrecognized or unclosed fences rather than silently dropping a proposed file.
        if (FENCE.matcher(answer).replaceAll("").lines()
                .anyMatch(s -> s.stripLeading().startsWith("```") || s.stripLeading().startsWith("~~~"))) {
            throw new IllegalArgumentException("Unrecognized or unclosed code fence");
        }
        if (files.isEmpty()) collect(answer, 1, false, files, manifest);
        if (!files.containsKey("ReservationService")) {
            throw new IllegalArgumentException("Missing ReservationService");
        }
        for (var entry : files.entrySet()) Files.writeString(source.resolve(entry.getKey() + ".java"), entry.getValue());
    }

    private static void collect(String code, long line, boolean fenced, Map<String, String> files,
                                List<String> manifest) {
        var type = TYPE.matcher(code);
        if (!type.find()) throw new IllegalArgumentException("No supported Java type at raw line " + line);
        var name = type.group(1);
        if (!EDITABLE.contains(name) || files.containsKey(name)) {
            throw new IllegalArgumentException("Out-of-scope or repeated type " + name + " at raw line " + line);
        }
        var declaration = PACKAGE_LINE.matcher(code);
        String change = "package unchanged";
        if (!declaration.find()) {
            code = "package " + PACKAGE + ";" + System.lineSeparator() + code;
            change = "inserted package line";
        } else if (!PACKAGE.equals(declaration.group(1))) {
            change = "replaced package name " + declaration.group(1) + " with " + PACKAGE;
            code = code.substring(0, declaration.start(1)) + PACKAGE + code.substring(declaration.end(1));
        }
        files.put(name, code);
        manifest.add("raw.md:" + line + " -> " + JAVA.resolve(name + ".java")
                + (fenced ? "; removed enclosing Markdown fence; " : "; no fence; ") + change);
    }

    private static long line(String text, int offset) {
        return text.substring(0, offset).chars().filter(c -> c == '\n').count() + 1;
    }

    private static String digest(Path path) throws IOException {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
