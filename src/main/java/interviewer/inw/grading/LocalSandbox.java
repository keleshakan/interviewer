package interviewer.inw.grading;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Runs the program in a separate JVM on this machine with memory, stack and CPU limits and an empty environment.
 * It can still read files and use the network; only {@link DockerSandbox} closes that.
 */
final class LocalSandbox implements Sandbox {

    /** Windows needs these for the JVM to work normally. */
    static final List<String> KEPT_ENV = List.of("SystemRoot", "TEMP", "TMP");

    private final Path javaExecutable;
    private final Duration timeout;

    LocalSandbox(Duration timeout) {
        this(javaExecutable(), timeout);
    }

    LocalSandbox(Path javaExecutable, Duration timeout) {
        this.javaExecutable = javaExecutable;
        this.timeout = timeout;
    }

    /**
     * The JVM options of every run, here and in the container. Reference solutions and candidates get the same ones,
     * so expected outputs stay valid.
     */
    static List<String> jvmOptions(String tmpDir) {
        return List.of(
                "-Xmx128m",
                // The same recursion depth on every machine: enough for a DFS over 10^4 nodes.
                "-Xss4m",
                "-XX:MaxMetaspaceSize=64m",
                "-XX:ActiveProcessorCount=1",
                // Short runs: starting fast matters more than the best compiled code.
                "-XX:TieredStopAtLevel=1",
                "-XX:+UseSerialGC",
                "-XX:-UsePerfData",
                // Out of memory ends the run at once instead of limping on.
                "-XX:+ExitOnOutOfMemoryError",
                "-Djava.io.tmpdir=" + tmpDir,
                // No windows and no Desktop.browse/open: a test program never needs a screen.
                "-Djava.awt.headless=true",
                // Fixed encoding and locale, so output like 3.14 does not depend on the machine's language settings.
                "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                "-Duser.language=en", "-Duser.country=US");
    }

    @Override
    public String name() {
        return "local";
    }

    @Override
    public Duration timeout() {
        return timeout;
    }

    @Override
    public List<String> keptEnvironment() {
        return KEPT_ENV;
    }

    @Override
    public List<String> command(String runId, Path dir, String mainClass) {
        List<String> command = new ArrayList<>();
        command.add(javaExecutable.toString());
        command.addAll(jvmOptions(dir.toString()));
        command.addAll(List.of("-cp", dir.toString(), mainClass));
        return command;
    }

    @Override
    public void cleanUp(String runId) {
        // CodeRunner already killed the JVM and everything it started.
    }

    private static Path javaExecutable() {
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
        return Path.of(System.getProperty("java.home"), "bin", windows ? "java.exe" : "java");
    }
}
