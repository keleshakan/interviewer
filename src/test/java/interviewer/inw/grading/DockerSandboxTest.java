package interviewer.inw.grading;

import interviewer.inw.grading.CodeRunner.RunResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class DockerSandboxTest {

    private final DockerSandbox sandbox = new DockerSandbox("eclipse-temurin:21-jre", "256m", 64,
            Duration.ofSeconds(10));

    @Test
    void theContainerHasNoNetworkAndOnlyReadsTheCompiledCode() {
        Path dir = Path.of("run-dir").toAbsolutePath();
        List<String> command = sandbox.command("abc", dir, "Main");

        assertThat(command.subList(0, 4)).containsExactly("docker", "run", "--rm", "-i");
        assertThat(command).containsSequence("--name", "interviewer-run-abc")
                // Pulling inside a run's time limit would time out every test; the probe checks the image instead.
                .containsSequence("--pull", "never")
                .containsSequence("--network", "none")
                .contains("--read-only")
                .containsSequence("--pids-limit", "64")
                .containsSequence("--memory", "256m")
                .containsSequence("--memory-swap", "256m")
                .containsSequence("--cpus", "1")
                .containsSequence("--cap-drop", "ALL")
                .containsSequence("--security-opt", "no-new-privileges")
                .containsSequence("--user", "65534:65534")
                .containsSequence("--tmpfs", "/tmp:rw,noexec,size=16m")
                .containsSequence("-v", dir + ":/code:ro")
                .containsSequence("-w", "/code")
                .containsSequence("eclipse-temurin:21-jre", "java");
        // The same JVM limits as the local sandbox, with the container's own temp folder.
        assertThat(command).containsAll(LocalSandbox.jvmOptions("/tmp"));
        assertThat(command.subList(command.size() - 3, command.size())).containsExactly("-cp", "/code", "Main");
    }

    @Test
    void everyRunGetsItsOwnContainerName() {
        String first = nameIn(sandbox.command(UUID.randomUUID().toString(), Path.of("d"), "Main"));
        String second = nameIn(sandbox.command(UUID.randomUUID().toString(), Path.of("d"), "Main"));

        assertThat(first).startsWith("interviewer-run-").isNotEqualTo(second);
    }

    @Test
    void theAvailabilityCheckAsksTheDaemonAndForThePulledImage() {
        assertThat(sandbox.versionCommand()).containsExactly("docker", "version", "--format", "{{.Server.Version}}");
        assertThat(sandbox.imageCommand())
                .containsExactly("docker", "image", "inspect", "--format", "{{.Id}}", "eclipse-temurin:21-jre");
    }

    @Test
    void onlyDockersOwnExitCodesCountAsSandboxFailures() {
        assertThat(sandbox.infrastructureFailure(125)).isTrue();
        assertThat(sandbox.infrastructureFailure(126)).isTrue();
        assertThat(sandbox.infrastructureFailure(127)).isTrue();
        // An exception (1), -XX:+ExitOnOutOfMemoryError (3) and the kernel's OOM kill (137) are the program's.
        assertThat(sandbox.infrastructureFailure(1)).isFalse();
        assertThat(sandbox.infrastructureFailure(3)).isFalse();
        assertThat(sandbox.infrastructureFailure(137)).isFalse();
    }

    @Test
    void cleanUpKillsTheContainerByName() {
        assertThat(sandbox.killCommand("abc")).containsExactly("docker", "kill", "interviewer-run-abc");
    }

    @Test
    void usesItsOwnTimeoutAndKeepsOnlyWhatTheDockerCliNeeds() {
        assertThat(sandbox.timeout()).isEqualTo(Duration.ofSeconds(10));
        assertThat(sandbox.keptEnvironment()).contains("DOCKER_HOST", "USERPROFILE", "HOME")
                .doesNotContain("LLM_API_KEY");
    }

    /** Only where Docker runs (it is not installed on every development machine). */
    @Test
    @EnabledIf("dockerAnswers")
    void runsAProgramInAContainerWithoutNetwork() {
        CodeRunner runner = new CodeRunner(Duration.ofSeconds(4), 4096, sandbox, () -> true, Clock.systemUTC());
        RunResult run = runner.execute("""
                public class Main {
                    public static void main(String[] args) throws Exception {
                        System.out.println(new java.util.Scanner(System.in).nextInt() * 2);
                        try (var socket = new java.net.Socket("1.1.1.1", 80)) {
                            System.out.println("network");
                        } catch (java.io.IOException e) {
                            System.out.println("no network");
                        }
                    }
                }
                """, List.of("21")).runs().get(0);

        assertThat(runner.sandboxName()).isEqualTo("docker");
        assertThat(run.passed("42\nno network")).as("status %s, error %s", run.status(), run.error()).isTrue();
    }

    static boolean dockerAnswers() {
        return new DockerSandbox("eclipse-temurin:21-jre", "256m", 64, Duration.ofSeconds(10)).available();
    }

    private static String nameIn(List<String> command) {
        return command.get(command.indexOf("--name") + 1);
    }
}
