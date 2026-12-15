package interviewer.inw.grading;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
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
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Compiles a Java program and runs it once per test input, each run in a separate JVM with a time, memory, stack
 * and output limit and an empty environment (so the program cannot read secrets such as API keys).
 * <p>
 * With the local sandbox the program can still read files and use the network; callers screen untrusted code with
 * {@link SourceGuard} first. Real isolation needs {@code code-runner.docker.enabled} and Docker
 * ({@link DockerSandbox}); when Docker does not answer, the local sandbox is used.
 */
@Component
public class CodeRunner {

    private static final Logger log = LoggerFactory.getLogger(CodeRunner.class);

    static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(4);
    static final int DEFAULT_MAX_OUTPUT_BYTES = 64 * 1024;

    private static final int MAX_SOURCE_CHARS = 50_000;
    private static final int MAX_COMPILE_ERROR_CHARS = 1500;
    private static final int MAX_ERROR_LINE_CHARS = 200;
    private static final String JVM_EXIT_PREFIX = "Terminating due to ";
    /** At most this many programs compile or run at the same time. */
    private static final int MAX_CONCURRENT = 2;
    /** Docker can be started or stopped while the app runs; checking costs a process start, so not every run. */
    static final Duration DOCKER_CHECK_INTERVAL = Duration.ofMinutes(5);

    private static final Pattern PACKAGE = Pattern.compile("^\\s*package\\s+([\\w.]+)\\s*;", Pattern.MULTILINE);
    private static final Pattern PUBLIC_TYPE = Pattern.compile(
            "^\\s*public\\s+(?:final\\s+|abstract\\s+)*(?:class|record|enum|interface)\\s+(\\w+)", Pattern.MULTILINE);

    private final int maxOutputBytes;
    private final Semaphore slots = new Semaphore(MAX_CONCURRENT);
    private final JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
    private final LocalSandbox local;
    /** Null when code-runner.docker.enabled is false. */
    private final Sandbox docker;
    private final BooleanSupplier dockerProbe;
    private final Clock clock;

    // Guarded by this: the last answer of the Docker check and when it was asked.
    private Boolean dockerUp;
    private Instant dockerCheckedAt;

    /** The local sandbox only. */
    public CodeRunner() {
        this(DEFAULT_TIMEOUT, DEFAULT_MAX_OUTPUT_BYTES);
    }

    CodeRunner(Duration timeout, int maxOutputBytes) {
        this(timeout, maxOutputBytes, null, () -> false, Clock.systemUTC());
    }

    @Autowired
    public CodeRunner(@Value("${code-runner.docker.enabled:false}") boolean dockerEnabled,
                      @Value("${code-runner.docker.image:eclipse-temurin:21-jre}") String image,
                      @Value("${code-runner.docker.memory:256m}") String memory,
                      @Value("${code-runner.docker.pids-limit:64}") int pidsLimit,
                      @Value("${code-runner.docker.timeout:10s}") Duration dockerTimeout,
                      Clock clock) {
        this(DEFAULT_TIMEOUT, DEFAULT_MAX_OUTPUT_BYTES,
                dockerEnabled ? new DockerSandbox(image, memory, pidsLimit, dockerTimeout) : null, clock);
    }

    private CodeRunner(Duration timeout, int maxOutputBytes, DockerSandbox docker, Clock clock) {
        this(timeout, maxOutputBytes, docker, docker == null ? () -> false : docker::available, clock);
    }

    /** {@code dockerProbe} answers whether Docker can be used; tests pass fakes for both. */
    CodeRunner(Duration timeout, int maxOutputBytes, Sandbox docker, BooleanSupplier dockerProbe, Clock clock) {
        this.maxOutputBytes = maxOutputBytes;
        this.local = new LocalSandbox(timeout);
        this.docker = docker;
        this.dockerProbe = dockerProbe;
        this.clock = clock;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void logSandbox() {
        log.info("Candidate code runs in the {} sandbox", sandboxName());
    }

    /** "local" or "docker": where the next program would run. */
    public String sandboxName() {
        return sandbox().name();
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
            Sandbox sandbox = sandbox();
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
            sandbox.prepare(dir);
            List<RunResult> runs = new ArrayList<>();
            for (String input : inputs) {
                runs.add(run(sandbox, dir, mainClass, input));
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
            // --release 21: the container's JRE is 21, and so is the project.
            List<String> options = List.of("-proc:none", "--release", "21", "-encoding", "UTF-8", "-nowarn",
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

    private RunResult run(Sandbox sandbox, Path dir, String mainClass, String input)
            throws IOException, InterruptedException {
        String runId = UUID.randomUUID().toString();
        ProcessBuilder builder = new ProcessBuilder(sandbox.command(runId, dir, mainClass)).directory(dir.toFile());
        Sandbox.restrictEnvironment(builder, sandbox.keptEnvironment());

        Process process = builder.start();
        boolean ended = false;
        try {
            OutputCollector stdout = new OutputCollector(process.getInputStream(), process);
            OutputCollector stderr = new OutputCollector(process.getErrorStream(), process);
            Thread.ofVirtual().start(() -> writeInput(process, input));

            if (!process.waitFor(sandbox.timeout().toMillis(), TimeUnit.MILLISECONDS)) {
                return new RunResult(Status.TIMEOUT, "", null);
            }
            stdout.await();
            stderr.await();
            if (stdout.overflowed() || stderr.overflowed()) {
                return new RunResult(Status.OUTPUT_LIMIT, "", null);
            }
            if (sandbox.infrastructureFailure(process.exitValue())) {
                // Not the program's fault: fail the grading or the reference run instead of scoring a crash.
                throw new IllegalStateException("The " + sandbox.name() + " sandbox could not run the program (exit "
                        + process.exitValue() + "): " + firstLine(stderr.text()));
            }
            ended = true;
            if (process.exitValue() != 0) {
                String error = firstLine(stderr.text());
                return new RunResult(Status.RUNTIME_ERROR, stdout.text(),
                        error != null ? error : jvmExitReason(stdout.text()));
            }
            return new RunResult(Status.OK, stdout.text(), null);
        } finally {
            kill(process);
            if (!ended) {
                sandbox.cleanUp(runId);
            }
        }
    }

    /** Docker when it is enabled and answers, else local; logs once each time that changes. */
    private synchronized Sandbox sandbox() {
        if (docker == null) {
            return local;
        }
        Instant now = clock.instant();
        if (dockerCheckedAt == null || !now.isBefore(dockerCheckedAt.plus(DOCKER_CHECK_INTERVAL))) {
            boolean up = dockerProbe.getAsBoolean();
            if (dockerUp == null || up != dockerUp) {
                if (up) {
                    log.info("Docker answers: candidate code runs in throw-away containers");
                } else {
                    log.warn("code-runner.docker.enabled is true but Docker does not answer or lacks the image: "
                            + "candidate code runs on this machine without container isolation");
                }
            }
            dockerUp = up;
            dockerCheckedAt = now;
        }
        return dockerUp ? docker : local;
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

    /** -XX:+ExitOnOutOfMemoryError reports on standard output: "Terminating due to java.lang.OutOfMemoryError: ...". */
    private static String jvmExitReason(String stdout) {
        return stdout.lines()
                .filter(line -> line.startsWith(JVM_EXIT_PREFIX))
                .map(line -> truncate(line.substring(JVM_EXIT_PREFIX.length()).strip(), MAX_ERROR_LINE_CHARS))
                .reduce((first, last) -> last)
                .orElse(null);
    }

    private static String firstLine(String text) {
        String line = text.lines().filter(l -> !l.isBlank()).findFirst().orElse("").strip();
        return line.isEmpty() ? null : truncate(line, MAX_ERROR_LINE_CHARS);
    }

    private static String truncate(String text, int maxChars) {
        return text.length() <= maxChars ? text : text.substring(0, maxChars) + "...";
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
