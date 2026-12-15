package interviewer.inw.grading;

import interviewer.inw.grading.CodeRunner.Execution;
import interviewer.inw.grading.CodeRunner.RunResult;
import interviewer.inw.grading.CodeRunner.Status;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CodeRunnerTest {

    private static final String SUM = """
            import java.util.Scanner;

            public class Main {
                public static void main(String[] args) {
                    Scanner in = new Scanner(System.in);
                    System.out.println(in.nextInt() + in.nextInt());
                }
            }
            """;

    private final CodeRunner runner = new CodeRunner(Duration.ofSeconds(3), 4096);

    @Test
    void runsTheProgramOncePerInput() {
        Execution execution = runner.execute(SUM, List.of("1 2", "40\n2\n"));

        assertThat(execution.compiled()).isTrue();
        assertThat(execution.runs()).extracting(RunResult::status).containsExactly(Status.OK, Status.OK);
        assertThat(execution.runs().get(0).passed("3")).isTrue();
        assertThat(execution.runs().get(1).passed("42\n")).isTrue();
    }

    @Test
    void wrongOutputDoesNotPass() {
        RunResult run = runner.execute(SUM, List.of("1 2")).runs().get(0);

        assertThat(run.status()).isEqualTo(Status.OK);
        assertThat(run.passed("4")).isFalse();
    }

    @Test
    void reportsCompileErrorsWithTheLine() {
        Execution execution = runner.execute("""
                public class Main {
                    public static void main(String[] args) {
                        int x = "text";
                    }
                }
                """, List.of("1"));

        assertThat(execution.compiled()).isFalse();
        assertThat(execution.compileError()).startsWith("Line 3:").contains("incompatible types");
        assertThat(execution.runs()).isEmpty();
    }

    @Test
    void stopsAProgramThatRunsTooLong() {
        RunResult run = runner.execute("""
                public class Main {
                    public static void main(String[] args) {
                        while (true) { }
                    }
                }
                """, List.of("")).runs().get(0);

        assertThat(run.status()).isEqualTo(Status.TIMEOUT);
    }

    @Test
    void reportsAnUncaughtExceptionAsRuntimeError() {
        RunResult run = runner.execute("""
                public class Main {
                    public static void main(String[] args) {
                        System.out.println("before");
                        int[] values = new int[1];
                        System.out.println(values[5]);
                    }
                }
                """, List.of("")).runs().get(0);

        assertThat(run.status()).isEqualTo(Status.RUNTIME_ERROR);
        assertThat(run.error()).contains("ArrayIndexOutOfBoundsException");
        assertThat(run.passed("before")).isFalse();
    }

    @Test
    void stopsAProgramThatPrintsTooMuch() {
        RunResult run = runner.execute("""
                public class Main {
                    public static void main(String[] args) {
                        while (true) {
                            System.out.println("spam spam spam spam spam spam spam spam");
                        }
                    }
                }
                """, List.of("")).runs().get(0);

        assertThat(run.status()).isEqualTo(Status.OUTPUT_LIMIT);
    }

    @Test
    void theProgramCannotReadTheAppsEnvironment() {
        RunResult run = runner.execute("""
                public class Main {
                    public static void main(String[] args) {
                        System.out.println(System.getenv("PATH") == null);
                    }
                }
                """, List.of("")).runs().get(0);

        assertThat(run.passed("true")).isTrue();
    }

    @Test
    void usesAFixedLocaleForNumberFormatting() {
        RunResult run = runner.execute("""
                public class Main {
                    public static void main(String[] args) {
                        System.out.println(String.format("%.2f", 3.14159));
                    }
                }
                """, List.of("")).runs().get(0);

        assertThat(run.passed("3.14")).isTrue();
    }

    @Test
    void runsAPublicClassWithAnotherNameInAPackage() {
        RunResult run = runner.execute("""
                package com.example;

                public class Solution {
                    public static void main(String[] args) {
                        System.out.println("ok");
                    }
                }
                """, List.of("")).runs().get(0);

        assertThat(run.passed("ok")).isTrue();
    }

    @Test
    void comparesOutputsIgnoringLineEndingsAndTrailingWhitespace() {
        assertThat(CodeRunner.normalizeOutput("1 2  \r\n3\r\n\r\n")).isEqualTo("1 2\n3");
        assertThat(CodeRunner.normalizeOutput(null)).isEmpty();
        assertThat(new RunResult(Status.OK, "a\r\nb \n", null).passed("a\nb")).isTrue();
        assertThat(new RunResult(Status.OK, "a b", null).passed("ab")).isFalse();
    }

    @Test
    void theLocalSandboxLimitsMemoryStackAndCpu() {
        Path dir = Path.of("run-dir");
        List<String> command = new LocalSandbox(Path.of("java"), Duration.ofSeconds(4)).command("id", dir, "Main");

        assertThat(command.getFirst()).isEqualTo("java");
        assertThat(command).contains("-Xmx128m", "-Xss4m", "-XX:MaxMetaspaceSize=64m", "-XX:ActiveProcessorCount=1",
                "-XX:TieredStopAtLevel=1", "-XX:+UseSerialGC", "-XX:-UsePerfData", "-XX:+ExitOnOutOfMemoryError",
                "-Djava.io.tmpdir=" + dir, "-Djava.awt.headless=true", "-Dfile.encoding=UTF-8",
                "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8", "-Duser.language=en", "-Duser.country=US");
        assertThat(command.subList(command.size() - 3, command.size())).containsExactly("-cp", dir.toString(), "Main");
    }

    @Test
    void aSandboxFailureIsAnErrorNotACrashOfTheProgram() {
        // Exit code 125 stands for "docker could not start the container".
        Sandbox failing = new Sandbox() {
            private final LocalSandbox local = new LocalSandbox(Duration.ofSeconds(3));

            @Override
            public String name() {
                return "fake";
            }

            @Override
            public Duration timeout() {
                return local.timeout();
            }

            @Override
            public List<String> keptEnvironment() {
                return local.keptEnvironment();
            }

            @Override
            public List<String> command(String runId, Path dir, String mainClass) {
                return local.command(runId, dir, mainClass);
            }

            @Override
            public boolean infrastructureFailure(int exitCode) {
                return exitCode == 125;
            }

            @Override
            public void cleanUp(String runId) {
            }
        };
        CodeRunner withFailingSandbox = new CodeRunner(Duration.ofSeconds(3), 4096, failing, () -> true,
                Clock.systemUTC());

        assertThatThrownBy(() -> withFailingSandbox.execute("""
                public class Main {
                    public static void main(String[] args) {
                        System.err.println("docker: Error response from daemon");
                        System.exit(125);
                    }
                }
                """, List.of(""))).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("fake sandbox could not run the program (exit 125)")
                .hasMessageContaining("Error response from daemon");
        // Any other exit code is still the program's own failure.
        RunResult run = withFailingSandbox.execute("""
                public class Main {
                    public static void main(String[] args) {
                        System.exit(1);
                    }
                }
                """, List.of("")).runs().get(0);
        assertThat(run.status()).isEqualTo(Status.RUNTIME_ERROR);
    }

    @Test
    void deepRecursionHasEnoughStack() {
        RunResult run = runner.execute("""
                public class Main {
                    static int depth(int n) {
                        return n == 0 ? 0 : 1 + depth(n - 1);
                    }

                    public static void main(String[] args) {
                        System.out.println(depth(50_000));
                    }
                }
                """, List.of("")).runs().get(0);

        assertThat(run.passed("50000")).as("status %s, error %s", run.status(), run.error()).isTrue();
    }

    @Test
    void allocatingTooMuchMemoryEndsAsARuntimeError() {
        RunResult run = runner.execute("""
                import java.util.ArrayList;
                import java.util.List;

                public class Main {
                    public static void main(String[] args) {
                        List<byte[]> chunks = new ArrayList<>();
                        for (int i = 0; i < 1024; i++) {
                            chunks.add(new byte[1024 * 1024]);
                        }
                        System.out.println(chunks.size());
                    }
                }
                """, List.of("")).runs().get(0);

        assertThat(run.status()).isEqualTo(Status.RUNTIME_ERROR);
        assertThat(run.error()).contains("OutOfMemoryError");
    }

    @Test
    void withDockerEnabledButNotAnsweringTheLocalSandboxIsUsed() {
        AtomicInteger checks = new AtomicInteger();
        CodeRunner withDocker = new CodeRunner(Duration.ofSeconds(3), 4096, docker(), () -> {
            checks.incrementAndGet();
            return false;
        }, Clock.systemUTC());

        assertThat(withDocker.sandboxName()).isEqualTo("local");
        assertThat(withDocker.execute(SUM, List.of("1 2")).runs().get(0).passed("3")).isTrue();
        // The answer is remembered, not asked again for every run.
        assertThat(checks).hasValue(1);
    }

    @Test
    void dockerIsUsedWhenItAnswersAndCheckedAgainAfterAWhile() {
        AtomicBoolean up = new AtomicBoolean(true);
        AtomicInteger checks = new AtomicInteger();
        MutableClock clock = new MutableClock(Instant.parse("2026-12-15T10:00:00Z"));
        CodeRunner withDocker = new CodeRunner(Duration.ofSeconds(3), 4096, docker(), () -> {
            checks.incrementAndGet();
            return up.get();
        }, clock);

        assertThat(withDocker.sandboxName()).isEqualTo("docker");
        up.set(false);
        clock.advance(CodeRunner.DOCKER_CHECK_INTERVAL.minusSeconds(1));
        assertThat(withDocker.sandboxName()).isEqualTo("docker");
        assertThat(checks).hasValue(1);

        clock.advance(Duration.ofSeconds(1));
        assertThat(withDocker.sandboxName()).isEqualTo("local");
        assertThat(checks).hasValue(2);
    }

    @Test
    void withDockerDisabledDockerIsNeverChecked() {
        CodeRunner disabled = new CodeRunner(false, "eclipse-temurin:21-jre", "256m", 64, Duration.ofSeconds(10),
                Clock.systemUTC());

        assertThat(disabled.sandboxName()).isEqualTo("local");
    }

    private static DockerSandbox docker() {
        return new DockerSandbox("eclipse-temurin:21-jre", "256m", 64, Duration.ofSeconds(10));
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }
}
