package booking.harness;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import javax.lang.model.element.Modifier;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;

import com.sun.source.tree.ClassTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.Trees;

/** Mechanical extraction only. This never compiles or executes a submission or applies SQL. */
public final class Submission {
    private static final String PACKAGE = "booking.fixture";
    private static final String MIGRATION = "V2__booking.sql";
    private static final Set<String> FIXED_TYPES =
            Set.of("booking", "room", "invalidinterval", "roomnotfound", "roomunavailable");
    private static final Pattern MARKER = Pattern.compile("(?m)^\\h*(`{3,}|~{3,})([^\\r\\n]*)(?:\\R|\\z)");
    private static final Pattern NEWLINE = Pattern.compile("\\R");
    private static final Pattern JAVA_HEADING = Pattern.compile("[\\p{javaJavaIdentifierStart}]"
            + "[\\p{javaJavaIdentifierPart}]*\\.java");
    // Same conservative test as Arm B, including cues inside comments and strings.
    private static final Pattern DECLARATION_CUE =
            Pattern.compile("\\b(?:class|interface|enum|record|package|import)\\b|\\\\u");
    private static final Pattern SQL_CUE = Pattern.compile("(?im)^\\h*(?:--\\h|"
            + "(?:create|alter|drop|truncate|insert|update|delete|select|with|grant|revoke|set|do)\\h+\\S)");
    private static final Pattern RESERVED_FILE =
            Pattern.compile("(?i:CON|PRN|AUX|NUL|COM[1-9¹²³]|LPT[1-9¹²³])");

    enum Mode { PRIMARY, SECONDARY }

    record Extracted(Map<String, String> javaFiles, String migration) {
        Extracted {
            javaFiles = Collections.unmodifiableMap(new LinkedHashMap<>(javaFiles));
        }
    }

    /** Stage an answer without overwriting existing evidence. The parent of the evidence directory must exist. */
    public static void main(String[] args) throws IOException {
        if (args.length != 2) throw new IllegalArgumentException("Usage: Submission <raw.md> <new-evidence-dir>");
        Mode mode = switch (System.getProperty("extraction", "primary")) {
            case "primary" -> Mode.PRIMARY;
            case "secondary" -> Mode.SECONDARY;
            default -> throw new IllegalArgumentException("extraction must be primary or secondary");
        };
        stage(Path.of(args[0]), Path.of(args[1]), mode);
    }

    static void stage(Path raw, Path evidence, Mode mode) throws IOException {
        Files.createDirectory(evidence);
        Path saved = Files.copy(raw, evidence.resolve("raw.md"));
        var manifest = new StringBuilder("raw.md sha256=").append(digest(saved)).append('\n');
        try {
            var answer = extract(Files.readString(saved), mode, manifest);
            var sources = Files.createDirectory(evidence.resolve("sources"));
            for (var entry : answer.javaFiles().entrySet()) {
                writeSource(sources, entry.getKey(), entry.getValue(), manifest);
            }
            if (answer.migration() != null) writeSource(sources, MIGRATION, answer.migration(), manifest);
        } catch (IllegalArgumentException rejection) {
            manifest.append("Non-runnable: ").append(rejection.getMessage()).append('\n');
            throw rejection;
        } finally {
            Files.writeString(evidence.resolve("extraction-manifest.txt"), manifest);
        }
    }

    static Extracted extract(String answer, Mode mode, StringBuilder manifest) throws IOException {
        manifest.append("Extraction mode: ").append(mode.name().toLowerCase(Locale.ROOT)).append('\n');
        var files = new LinkedHashMap<String, String>();
        var names = new HashSet<String>();
        String migration = null;
        var opening = MARKER.matcher(answer);
        int next = 0;
        boolean fenced = false;
        while (opening.find(next)) {
            fenced = true;
            var marker = opening.group(1);
            var language = opening.group(2).strip();
            var heading = priorHeading(answer, opening.start());
            long firstLine = line(answer, opening.start());
            if (!marker.startsWith("`") || !Set.of("", "java", "sql").contains(language)) {
                throw invalid(firstLine, "Unsupported code fence");
            }
            var closing = Pattern.compile("(?m)^\\h*" + Pattern.quote(marker) + "\\h*(?:\\R|\\z)").matcher(answer);
            if (!closing.find(opening.end())) throw invalid(firstLine, "Unclosed code fence");
            String code = answer.substring(opening.end(), closing.start());
            next = closing.end();
            if (language.equals("sql") || MIGRATION.equals(heading)
                    || (language.isEmpty() && SQL_CUE.matcher(code).find())) {
                if (!language.equals("sql") || !MIGRATION.equals(heading) || code.isBlank()) {
                    throw invalid(firstLine, "Expected a nonempty sql fence directly below " + MIGRATION);
                }
                if (migration != null) throw invalid(firstLine, "Repeated " + MIGRATION);
                migration = code;
                manifest.append("raw.md:").append(line(answer, opening.end())).append(" -> ").append(MIGRATION)
                        .append("; removed enclosing Markdown fence; SQL body unchanged\n");
            } else if (mode == Mode.SECONDARY && heading == null && !code.isBlank()
                    && !DECLARATION_CUE.matcher(code).find()) {
                manifest.append("Ignored standalone snippet at raw.md lines ").append(firstLine)
                        .append('–').append(line(answer, closing.start())).append(" (verbatim fence follows):\n")
                        .append(answer, opening.start(), next);
                if (next == answer.length() && !answer.endsWith("\n") && !answer.endsWith("\r")) manifest.append('\n');
            } else {
                collectJava(code, heading, line(answer, opening.end()), true, files, names, manifest);
            }
        }
        if (!fenced) collectJava(answer, null, 1, false, files, names, manifest);
        if (!files.containsKey("BookingService.java")) throw new IllegalArgumentException("Missing BookingService");
        return new Extracted(files, migration);
    }

    private static void collectJava(String code, String heading, long line, boolean fenced, Map<String, String> files,
                                    Set<String> seen, StringBuilder manifest) throws IOException {
        var input = new SimpleJavaFileObject(URI.create("string:///Extracted.java"), JavaFileObject.Kind.SOURCE) {
            @Override public CharSequence getCharContent(boolean ignoreEncodingErrors) { return code; }
        };
        var compiler = ToolProvider.getSystemJavaCompiler();
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        try (var manager = compiler.getStandardFileManager(diagnostics, Locale.ROOT, java.nio.charset.StandardCharsets.UTF_8)) {
            var task = (JavacTask) compiler.getTask(null, manager, diagnostics,
                    List.of("--release", "21", "-proc:none"), null, List.of(input));
            var unit = task.parse().iterator().next();
            var errors = diagnostics.getDiagnostics().stream().filter(d -> d.getKind() == Diagnostic.Kind.ERROR).toList();
            if (!errors.isEmpty()) throw invalid(line, "Not a complete Java file: " + errors.getFirst().getMessage(Locale.ROOT));
            var types = unit.getTypeDecls().stream().filter(ClassTree.class::isInstance)
                    .map(ClassTree.class::cast).toList();
            var publicTypes = types.stream().filter(t -> t.getModifiers().getFlags().contains(Modifier.PUBLIC)).toList();
            if (types.isEmpty()) throw invalid(line, "No supported Java type");
            if (publicTypes.size() > 1 || (publicTypes.isEmpty() && types.size() != 1)) {
                throw invalid(line, "Ambiguous Java filename");
            }
            var owner = publicTypes.isEmpty() ? types.getFirst() : publicTypes.getFirst();
            String file = owner.getSimpleName() + ".java";
            if (heading != null && !heading.equals(file)) {
                throw invalid(line, "Java heading " + heading + " does not match " + file);
            }
            for (var type : types) {
                String name = type.getSimpleName().toString();
                String key = name.toLowerCase(Locale.ROOT);
                if (FIXED_TYPES.contains(key) || RESERVED_FILE.matcher(name).matches()) {
                    throw invalid(line, "Out-of-scope or nonportable type " + name);
                }
                Tree.Kind expected = switch (key) {
                    case "bookingservice" -> Tree.Kind.CLASS;
                    case "roomrepository", "bookingrepository" -> Tree.Kind.INTERFACE;
                    default -> null;
                };
                if (expected != null && (!Set.of("BookingService", "RoomRepository", "BookingRepository").contains(name)
                        || owner != type || expected != type.getKind())) {
                    throw invalid(line, "Expected a separate " + expected.name().toLowerCase(Locale.ROOT) + " file for " + name);
                }
                if (!seen.add(key)) throw invalid(line, "Repeated type " + name);
            }
            String change = "package unchanged";
            String normalized = code;
            var declaration = unit.getPackageName();
            if (declaration == null) {
                var newline = NEWLINE.matcher(code);
                normalized = "package " + PACKAGE + ";" + (newline.find() ? newline.group() : "\n") + code;
                change = "inserted package line";
            } else if (!PACKAGE.equals(declaration.toString())) {
                var positions = Trees.instance(task).getSourcePositions();
                int start = Math.toIntExact(positions.getStartPosition(unit, declaration));
                int end = Math.toIntExact(positions.getEndPosition(unit, declaration));
                normalized = code.substring(0, start) + PACKAGE + code.substring(end);
                change = "replaced package name " + declaration + " with " + PACKAGE;
            }
            files.put(file, normalized);
            manifest.append("raw.md:").append(line).append(" -> ").append(file)
                    .append(fenced ? "; removed enclosing Markdown fence; " : "; no fence; ").append(change).append('\n');
        }
    }

    private static String priorHeading(String answer, int fenceStart) {
        int end = fenceStart;
        if (end > 0 && answer.charAt(end - 1) == '\n') end--;
        if (end > 0 && answer.charAt(end - 1) == '\r') end--;
        int start = Math.max(answer.lastIndexOf('\n', end - 1), answer.lastIndexOf('\r', end - 1)) + 1;
        String heading = answer.substring(start, end).strip().replaceFirst("^#{1,6}\\h+", "");
        if (heading.length() > 1 && heading.startsWith("`") && heading.endsWith("`")) {
            heading = heading.substring(1, heading.length() - 1);
        } else if (heading.length() > 3 && heading.startsWith("**") && heading.endsWith("**")) {
            heading = heading.substring(2, heading.length() - 2);
        }
        return MIGRATION.equals(heading) || JAVA_HEADING.matcher(heading).matches() ? heading : null;
    }

    private static void writeSource(Path folder, String filename, String source, StringBuilder manifest) throws IOException {
        var path = Files.writeString(folder.resolve(filename), source);
        manifest.append("sources/").append(filename).append(" sha256=").append(digest(path)).append('\n');
    }

    private static IllegalArgumentException invalid(long line, String message) {
        return new IllegalArgumentException(message + " at raw.md line " + line);
    }

    private static long line(String text, int offset) {
        return NEWLINE.matcher(text).region(0, offset).results().count() + 1;
    }

    private static String digest(Path path) throws IOException {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private Submission() {}
}
