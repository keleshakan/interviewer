package interviewer.inw.assessment;

import interviewer.inw.assessment.SnippetProgram.Kind;
import interviewer.inw.assessment.SnippetProgram.Outcome;
import interviewer.inw.grading.CodeRunner;
import interviewer.inw.grading.CodeRunner.RunResult;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SnippetProgramTest {

    private final CodeRunner runner = new CodeRunner();

    @Test
    void statementsAreWrappedIntoAMainMethod() {
        String source = SnippetProgram.build("""
                List<Integer> values = new ArrayList<>(List.of(3, 1, 2));
                Collections.sort(values);
                System.out.println(values);
                """).orElseThrow().source();

        assertThat(source).contains("import java.util.*;", "public class Main {",
                "public static void main(String[] args) throws Exception {");
        assertThat(run(source).passed("[1, 2, 3]")).isTrue();
    }

    @Test
    void theTypeDeclaringMainBecomesTheOnlyPublicOne() {
        String source = SnippetProgram.build("""
                package com.example;

                public class Counter {
                    int count;
                }

                class Demo {
                    @Override
                    public String toString() {
                        return "demo";
                    }

                    public static void main(String[] args) {
                        Counter counter = new Counter();
                        counter.count++;
                        System.out.println(counter.count + " " + new Demo());
                    }
                }
                """).orElseThrow().source();

        assertThat(source).doesNotContain("package").doesNotContain("public class Counter")
                .contains("public class Demo");
        assertThat(run(source).passed("1 demo")).isTrue();
    }

    @Test
    void theSnippetsOwnJavaImportsMoveToTheTop() {
        String source = SnippetProgram.build("""
                import java.time.LocalDate;

                System.out.println(LocalDate.of(2026, 12, 15).getDayOfWeek());
                """).orElseThrow().source();

        assertThat(source.indexOf("import java.time.LocalDate;")).isLessThan(source.indexOf("public class Main"));
        assertThat(run(source).passed("TUESDAY")).isTrue();
    }

    @Test
    void onlyStatementsAreMarkedAsWrapped() {
        assertThat(SnippetProgram.build("System.out.println(1);").orElseThrow().wrapped()).isTrue();
        assertThat(SnippetProgram.build("""
                class Demo {
                    public static void main(String[] args) {
                        System.out.println(1);
                    }
                }
                """).orElseThrow().wrapped()).isFalse();
    }

    @Test
    void snippetsThatCannotRunOnTheirOwnAreLeftOut() {
        // A method or a type without main: nothing says what to call.
        assertThat(SnippetProgram.build("""
                static int twice(int x) {
                    return 2 * x;
                }
                """)).isEmpty();
        assertThat(SnippetProgram.build("""
                class Cache {
                    private final Map<String, String> entries = new HashMap<>();
                }
                """)).isEmpty();
        assertThat(SnippetProgram.build("SELECT name FROM users WHERE id = 1;")).isEmpty();
        assertThat(SnippetProgram.build("with totals as (select 1) select * from totals")).isEmpty();
        assertThat(SnippetProgram.build("""
                @Transactional
                public void save(Order order) {
                    repository.save(order);
                }
                """)).isEmpty();
        assertThat(SnippetProgram.build("""
                import org.springframework.stereotype.Service;
                System.out.println(1);
                """)).isEmpty();
        assertThat(SnippetProgram.build("new ProcessBuilder(\"ls\").start();")).isEmpty();
        assertThat(SnippetProgram.build(" ")).isEmpty();
        assertThat(SnippetProgram.build(null)).isEmpty();
    }

    @Test
    void controlFlowIsNotMistakenForAMethod() {
        assertThat(SnippetProgram.build("""
                int total = 0;
                for (int i = 0; i < 3; i++) {
                    if (i % 2 == 0) {
                        total += i;
                    } else if (i > 5) {
                        total--;
                    }
                }
                synchronized (SnippetProgramTest.class) {
                    System.out.println(total);
                }
                """)).isPresent();
    }

    @Test
    void anEmailAddressIsNotAnAnnotation() {
        assertThat(SnippetProgram.build("String mail = \"dev@example.com\";\nSystem.out.println(mail);")).isPresent();
    }

    @Test
    void threadsRandomnessAndTimeAreNondeterministic() {
        assertThat(SnippetProgram.nondeterministic("new Thread(() -> System.out.println(1)).start();")).isTrue();
        assertThat(SnippetProgram.nondeterministic("ExecutorService pool = Executors.newFixedThreadPool(2);"))
                .isTrue();
        assertThat(SnippetProgram.nondeterministic("int n = new Random().nextInt(5);")).isTrue();
        assertThat(SnippetProgram.nondeterministic("long t = System.currentTimeMillis();")).isTrue();
        assertThat(SnippetProgram.nondeterministic("System.out.println(new Object().hashCode());")).isTrue();
        assertThat(SnippetProgram.nondeterministic("int x = 1;\nSystem.out.println(x + 1);")).isFalse();
    }

    @Test
    void unorderedCollectionsAssertAndArgsAreSkipped() {
        assertThat(SnippetProgram.nondeterministic("System.out.println(Set.of(1, 2, 3));")).isTrue();
        assertThat(SnippetProgram.nondeterministic("var m = Map.of(\"a\", 1, \"b\", 2);")).isTrue();
        assertThat(SnippetProgram.nondeterministic("var m = Map.ofEntries(Map.entry(\"a\", 1));")).isTrue();
        assertThat(SnippetProgram.nondeterministic("assert x > 0 : \"negative\";")).isTrue();
        assertThat(SnippetProgram.nondeterministic("""
                public static void main(String[] args) {
                    System.out.println(args.length);
                }
                """)).isTrue();
        // Only declaring args, as every main does, is fine; so are ordered collections.
        assertThat(SnippetProgram.nondeterministic("""
                public static void main(String... args) {
                    System.out.println(List.of(1, 2) + " " + new TreeSet<>(List.of(2, 1)));
                }
                """)).isFalse();
    }

    @Test
    void answersAreReadAsCompileErrorExceptionOrOutput() {
        assertThat(SnippetProgram.expected("Compilation error")).isEqualTo(new Outcome(Kind.COMPILE_ERROR, null));
        assertThat(SnippetProgram.expected("The code does not compile")).isEqualTo(
                new Outcome(Kind.COMPILE_ERROR, null));
        assertThat(SnippetProgram.expected("Compile-time error: x might not be initialized").kind())
                .isEqualTo(Kind.COMPILE_ERROR);
        assertThat(SnippetProgram.expected("Throws ArithmeticException"))
                .isEqualTo(new Outcome(Kind.EXCEPTION, "ArithmeticException"));
        assertThat(SnippetProgram.expected("java.lang.ArithmeticException: / by zero"))
                .isEqualTo(new Outcome(Kind.EXCEPTION, "ArithmeticException"));
        assertThat(SnippetProgram.expected("It prints `3 4`")).isEqualTo(new Outcome(Kind.OUTPUT, "3 4"));
        assertThat(SnippetProgram.expected("Output: \"abc\"")).isEqualTo(new Outcome(Kind.OUTPUT, "abc"));
        assertThat(SnippetProgram.expected("[1, 2, 3]")).isEqualTo(new Outcome(Kind.OUTPUT, "[1, 2, 3]"));
        // "compiles" alone does not claim a compile error.
        assertThat(SnippetProgram.expected("It compiles and runs fine").kind()).isEqualTo(Kind.OUTPUT);
    }

    @Test
    void normalizeTreatsLineBreaksLikeSpaces() {
        assertThat(SnippetProgram.normalize("1\r\n2  3\n\n")).isEqualTo("1 2 3");
        assertThat(SnippetProgram.normalize(null)).isEmpty();
    }

    private RunResult run(String source) {
        CodeRunner.Execution execution = runner.execute(source, List.of(""));
        assertThat(execution.compileError()).isNull();
        return execution.runs().get(0);
    }
}
