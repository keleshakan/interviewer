package interviewer.inw.grading;

import interviewer.inw.grading.CodeRunner.Execution;
import interviewer.inw.grading.CodeRunner.RunResult;
import interviewer.inw.grading.CodeRunner.Status;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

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
}
