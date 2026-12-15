package interviewer.inw.grading;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Runs each program in a throw-away container: no network, read-only file system, memory, CPU and process limits,
 * no capabilities, an unprivileged user. The program is compiled on this machine (javac runs no candidate code with
 * {@code -proc:none}); only the compiled classes are mounted, read-only.
 */
final class DockerSandbox implements Sandbox {

    private static final Logger log = LoggerFactory.getLogger(DockerSandbox.class);

    static final String CONTAINER_PREFIX = "interviewer-run-";

    /**
     * Only the docker CLI sees these (it needs them to find its configuration and the daemon); the container gets
     * none of the host's environment.
     */
    private static final List<String> KEPT_ENV = Stream.concat(LocalSandbox.KEPT_ENV.stream(), Stream.of(
            "PATH", "HOME", "USERPROFILE", "APPDATA", "LOCALAPPDATA", "ProgramData",
            "DOCKER_HOST", "DOCKER_CONTEXT", "DOCKER_CONFIG", "DOCKER_CERT_PATH", "DOCKER_TLS_VERIFY")).toList();

    /** For the availability check and for killing a container. */
    private static final Duration COMMAND_TIMEOUT = Duration.ofSeconds(5);

    private final String image;
    private final String memory;
    private final int pidsLimit;
    private final Duration timeout;
    /** The last image check, so a missing image is logged once and not every few minutes. */
    private volatile Boolean imageWasPresent;

    DockerSandbox(String image, String memory, int pidsLimit, Duration timeout) {
        this.image = image;
        this.memory = memory;
        this.pidsLimit = pidsLimit;
        this.timeout = timeout;
    }

    @Override
    public String name() {
        return "docker";
    }

    /** Longer than the local limit: starting a container takes about a second of it. */
    @Override
    public Duration timeout() {
        return timeout;
    }

    @Override
    public List<String> keptEnvironment() {
        return KEPT_ENV;
    }

    /**
     * The container runs as nobody, but temporary directories are readable by their owner only (POSIX; Windows and
     * Docker Desktop share the folder differently). Making this run's folder world-readable exposes only the
     * compiled program to other local users, and only until the folder is deleted after the runs.
     */
    @Override
    public void prepare(Path dir) throws IOException {
        if (!FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
            return;
        }
        try (Stream<Path> paths = Files.walk(dir)) {
            for (Path path : paths.toList()) {
                Files.setPosixFilePermissions(path,
                        PosixFilePermissions.fromString(Files.isDirectory(path) ? "rwxr-xr-x" : "rw-r--r--"));
            }
        }
    }

    @Override
    public List<String> command(String runId, Path dir, String mainClass) {
        List<String> command = new ArrayList<>(List.of("docker", "run", "--rm", "-i",
                "--pull", "never",
                "--name", containerName(runId),
                "--network", "none",
                "--read-only",
                "--pids-limit", String.valueOf(pidsLimit),
                "--memory", memory,
                "--memory-swap", memory,
                "--cpus", "1",
                "--cap-drop", "ALL",
                "--security-opt", "no-new-privileges",
                "--user", "65534:65534",
                "--tmpfs", "/tmp:rw,noexec,size=16m",
                "-v", dir.toAbsolutePath() + ":/code:ro",
                "-w", "/code",
                image,
                "java"));
        command.addAll(LocalSandbox.jvmOptions("/tmp"));
        command.addAll(List.of("-cp", "/code", mainClass));
        return command;
    }

    /** Killing the docker CLI does not stop its container, so the container is killed by name. */
    @Override
    public void cleanUp(String runId) {
        try {
            if (runQuietly(killCommand(runId)) != 0) {
                log.debug("docker kill {} failed; the container had probably ended already", containerName(runId));
            }
        } catch (IOException | RuntimeException e) {
            log.debug("Could not kill container {}", containerName(runId), e);
        }
    }

    List<String> killCommand(String runId) {
        return List.of("docker", "kill", containerName(runId));
    }

    /**
     * True when the docker daemon answers (not only the CLI) and the image is already pulled. Runs use
     * {@code --pull never}: pulling inside a run's time limit would time out every test.
     */
    boolean available() {
        try {
            if (runQuietly(versionCommand()) != 0) {
                return false;
            }
            boolean imagePresent = runQuietly(imageCommand()) == 0;
            if (!imagePresent && !Boolean.FALSE.equals(imageWasPresent)) {
                log.warn("The Docker image {} is not on this machine; run: docker pull {}", image, image);
            }
            imageWasPresent = imagePresent;
            return imagePresent;
        } catch (IOException | RuntimeException e) {
            // Typically: docker is not installed.
            return false;
        }
    }

    List<String> versionCommand() {
        return List.of("docker", "version", "--format", "{{.Server.Version}}");
    }

    List<String> imageCommand() {
        return List.of("docker", "image", "inspect", "--format", "{{.Id}}", image);
    }

    /**
     * 125: docker itself failed (daemon gone, bad option); 126 and 127: java could not be started in the image.
     * The candidate's program cannot cause these, as System.exit and Runtime.halt are screened out.
     */
    @Override
    public boolean infrastructureFailure(int exitCode) {
        return exitCode >= 125 && exitCode <= 127;
    }

    static String containerName(String runId) {
        return CONTAINER_PREFIX + runId;
    }

    /** The exit code, or -1 when the command did not finish within {@link #COMMAND_TIMEOUT}. */
    private int runQuietly(List<String> command) throws IOException {
        ProcessBuilder builder = new ProcessBuilder(command)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD);
        Sandbox.restrictEnvironment(builder, KEPT_ENV);
        Process process = builder.start();
        try {
            if (process.waitFor(COMMAND_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)) {
                return process.exitValue();
            }
            return -1;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return -1;
        } finally {
            process.destroyForcibly();
        }
    }
}
