package interviewer.inw.grading;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * How {@link CodeRunner} starts one run of a compiled program: a JVM on this machine ({@link LocalSandbox}) or a
 * throw-away container ({@link DockerSandbox}).
 */
interface Sandbox {

    /** "local" or "docker", for the log. */
    String name();

    /** Wall time one run may take before it is killed. */
    Duration timeout();

    /** The only environment variables the started process keeps. */
    List<String> keptEnvironment();

    /** Called once after compiling, before the runs, so the sandbox can read the compiled classes. */
    default void prepare(Path dir) throws IOException {
    }

    /**
     * The command that runs {@code mainClass} from the classes in {@code dir}. {@code runId} is unique per run, so
     * {@link #cleanUp} can find what this command started.
     */
    List<String> command(String runId, Path dir, String mainClass);

    /**
     * True when this exit code means the sandbox itself could not run the program, so the result says nothing
     * about the program.
     */
    default boolean infrastructureFailure(int exitCode) {
        return false;
    }

    /** Stops whatever a run left behind after it was killed (timeout or too much output). Never throws. */
    void cleanUp(String runId);

    /** Empties the environment of a process except {@code kept}, so the program cannot read secrets. */
    static void restrictEnvironment(ProcessBuilder builder, List<String> kept) {
        Map<String, String> environment = builder.environment();
        Map<String, String> keep = new HashMap<>();
        for (String name : kept) {
            String value = environment.get(name);
            if (value != null) {
                keep.put(name, value);
            }
        }
        environment.clear();
        environment.putAll(keep);
    }
}
