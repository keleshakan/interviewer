package interviewer.inw.grading;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Compiles a Java program and runs it once per test input, each run in a separate JVM with a time, memory and
 * output limit and an empty environment (so the program cannot read secrets such as API keys).
 * <p>
 * The program can still read files and use the network: fine for local use, but run this inside a container
 * (e.g. Docker) before untrusted candidates use the app.
 */
@Component
public class CodeRunner {

    private static final Logger log = LoggerFactory.getLogger(CodeRunner.class);

    static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(4);
    static final int DEFAULT_MAX_OUTPUT_BYTES = 64 * 1024;

    private static final int MAX_SOURCE_CHARS = 50_000;
    private static final int MAX_COMPILE_ERROR_CHARS = 1500;
    private static final int MAX_ERROR_LINE_CHARS = 200;
    /** At most this many programs compile or run at the same time. */
    private static final int MAX_CONCURRENT = 2;
    /** The only environment variables the program keeps; Windows needs these for the JVM to work normally. */
    private static final List<String> KEPT_ENV = List.of("SystemRoot", "TEMP", "TMP");

    private static final Pattern PACKAGE = Pattern.compile("^\\s*package\\s+([\\w.]+)\\s*;", Pattern.MULTILINE);
    private static final Pattern PUBLIC_TYPE = Pattern.compile(
            "^\\s*public\\s+(?:final\\s+|abstract\\s+)*(?:class|record|enum|interface)\\s+(\\w+)", Pattern.MULTILINE);

    private final Duration timeout;
    private final int maxOutputBytes;
    private final Semaphore slots = new Semaphore(MAX_CONCURRENT);
    private final JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
    private final Path javaExecutable = javaExecutable();

    public CodeRunner() {
        this(DEFAULT_TIMEOUT, DEFAULT_MAX_OUTPUT_BYTES);
    }

    CodeRunner(Duration timeout, int maxOutputBytes) {
        this.timeout = timeout;
        this.maxOutputBytes = maxOutputBytes;
    }

    /** False when the app runs on a JRE, which has no Java compiler. */
    public boolean isAvailable() {
        return compiler != null;
    }

    /** Compiles {@code source}, then runs it once per input, in order. */
    public Execution execute(String source, List<String> inputs) {
        if (!isAvailable()) {
            throw new IllegalStateException("No Java compiler available: run the app on a JDK, not a JRE");
        }
        if (source.length() > MAX_SOURCE_CHARS) {
            return new Execution("The code is too long to compile.", List.of());
        }
        try {
            slots.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting to run code", e);
        }
        Path dir = null;
        try {
            dir = Files.createTempDirectory("interviewer-run-");
            // A public class must live in a file of the same name; the program runs that class (Main by default).
            String typeName = find(PUBLIC_TYPE, source).orElse("Main");
            String mainClass = find(PACKAGE, source).map(pkg -> pkg + "." + typeName).orElse(typeName);
            Path file = dir.resolve(typeName + ".java");
            Files.writeString(file, source, StandardCharsets.UTF_8);

            String compileError = compile(file, dir);
            if (compileError != null) {
                return new Execution(compileError, List.of());
            }
            List<RunResult> runs = new ArrayList<>();
            for (String input : inputs) {
                runs.add(run(dir, mainClass, input));
            }
            return new Execution(null, runs);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not run the code", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while running code", e);
        } finally {
            slots.release();
            if (dir != null) {
                deleteQuietly(dir);
            }
        }
    }

    /** Line endings, trailing spaces and trailing blank lines don't count when comparing outputs. */
    public static String normalizeOutput(String text) {
        if (text == null) {
            return "";
        }
        return text.lines().map(String::stripTrailing).collect(Collectors.joining("\n")).stripTrailing();
    }

    /** Returns null when the code compiles, otherwise the first compiler errors. */
    private String compile(Path file, Path dir) throws IOException {
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        try (StandardJavaFileManager files = compiler.getStandardFileManager(diagnostics, Locale.ENGLISH,
                StandardCharsets.UTF_8)) {
            // -proc:none: no annotation processors, so nothing from the code runs inside this app.
            // -classpath: only the program itself, not the app's own libraries.
            List<String> options = List.of("-proc:none", "-encoding", "UTF-8", "-nowarn",
                    "-d", dir.toString(), "-classpath", dir.toString());
            Boolean compiled = compiler.getTask(new StringWriter(), files, diagnostics, options, null,
                    files.getJavaFileObjects(file)).call();
            if (Boolean.TRUE.equals(compiled)) {
                return null;
            }
        }
        String errors = diagnostics.getDiagnostics().stream()
                .filter(d -> d.getKind() == Diagnostic.Kind.ERROR)
                .limit(5)
                .map(d -> "Line " + d.getLineNumber() + ": " + d.getMessage(Locale.ENGLISH))
                .collect(Collectors.joining("\n"));
        return truncate(errors.isBlank() ? "The code does not compile." : errors, MAX_COMPILE_ERROR_CHARS);
    }

    private RunResult run(Path dir, String mainClass, String input) throws IOException, InterruptedException {
        // Fixed encoding and locale, so output like 3.14 does not depend on the machine's language settings.
        ProcessBuilder builder = new ProcessBuilder(javaExecutable.toString(), "-Xmx128m", "-XX:+UseSerialGC",
                "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                "-Duser.language=en", "-Duser.country=US", "-cp", dir.toString(), mainClass)
                .directory(dir.toFile());
        Map<String, String> environment = builder.environment();
        Map<String, String> kept = new HashMap<>();
        for (String name : KEPT_ENV) {
            String value = environment.get(name);
            if (value != null) {
                kept.put(name, value);
            }
        }
        environment.clear();
        environment.putAll(kept);

        Process process = builder.start();
        try {
            OutputCollector stdout = new OutputCollector(process.getInputStream(), process);
            OutputCollector stderr = new OutputCollector(process.getErrorStream(), process);
            Thread.ofVirtual().start(() -> writeInput(process, input));

            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                return new RunResult(Status.TIMEOUT, "", null);
            }
            stdout.await();
            stderr.await();
            if (stdout.overflowed() || stderr.overflowed()) {
                return new RunResult(Status.OUTPUT_LIMIT, "", null);
            }
            if (process.exitValue() != 0) {
                return new RunResult(Status.RUNTIME_ERROR, stdout.text(), firstLine(stderr.text()));
            }
            return new RunResult(Status.OK, stdout.text(), null);
        } finally {
            kill(process);
        }
    }

    private static void writeInput(Process process, String input) {
        String text = input == null ? "" : input.replace("\r\n", "\n");
        if (!text.endsWith("\n")) {
            text += "\n";
        }
        try (OutputStream stdin = process.getOutputStream()) {
            stdin.write(text.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            // The program ended without reading all of its input.
        }
    }

    /** Kills the program and anything it started. */
    private static void kill(Process process) {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        if (process.isAlive()) {
            process.destroyForcibly();
            try {
                // Windows keeps the files locked until the process is gone; wait so the temp dir can be deleted.
                process.waitFor(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static void deleteQuietly(Path dir) {
        try (Stream<Path> paths = Files.walk(dir)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException e) {
                    log.debug("Could not delete {}", path, e);
                }
            });
        } catch (IOException e) {
            log.debug("Could not delete {}", dir, e);
        }
    }

    private static Optional<String> find(Pattern pattern, String source) {
        Matcher matcher = pattern.matcher(source);
        return matcher.find() ? Optional.of(matcher.group(1)) : Optional.empty();
    }

    private static String firstLine(String text) {
        String line = text.lines().filter(l -> !l.isBlank()).findFirst().orElse("").strip();
        return line.isEmpty() ? null : truncate(line, MAX_ERROR_LINE_CHARS);
    }

    private static String truncate(String text, int maxChars) {
        return text.length() <= maxChars ? text : text.substring(0, maxChars) + "...";
    }

    private static Path javaExecutable() {
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
        return Path.of(System.getProperty("java.home"), "bin", windows ? "java.exe" : "java");
    }

    public enum Status { OK, RUNTIME_ERROR, TIMEOUT, OUTPUT_LIMIT }

    /** One run of the program: its standard output, and for a runtime error the first line of standard error. */
    public record RunResult(Status status, String output, String error) {

        public boolean passed(String expectedOutput) {
            return status == Status.OK && normalizeOutput(output).equals(normalizeOutput(expectedOutput));
        }
    }

    /** {@code compileError} is null when the code compiled; {@code runs} then has one result per input, in order. */
    public record Execution(String compileError, List<RunResult> runs) {

        public boolean compiled() {
            return compileError == null;
        }
    }

    /** Reads a stream on its own thread, keeping at most maxOutputBytes; kills the program when it writes more. */
    private final class OutputCollector {

        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        private final Thread thread;
        private volatile boolean overflowed;

        OutputCollector(InputStream stream, Process process) {
            thread = Thread.ofVirtual().start(() -> {
                byte[] chunk = new byte[8192];
                try (stream) {
                    int read;
                    while ((read = stream.read(chunk)) != -1) {
                        if (buffer.size() + read > maxOutputBytes) {
                            overflowed = true;
                            kill(process);
                            return;
                        }
                        buffer.write(chunk, 0, read);
                    }
                } catch (IOException e) {
                    // The stream closes when the program is killed.
                }
            });
        }

        void await() throws InterruptedException {
            // A child process the program started can keep the stream open; don't wait for it forever.
            thread.join(Duration.ofSeconds(2));
        }

        boolean overflowed() {
            return overflowed;
        }

        String text() {
            return buffer.toString(StandardCharsets.UTF_8);
        }
    }
}
