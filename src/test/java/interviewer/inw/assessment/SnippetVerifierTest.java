package interviewer.inw.assessment;

import interviewer.inw.assessment.AssessmentGenerator.LlmMultipleChoice;
import interviewer.inw.assessment.AssessmentGenerator.LlmWrongAnswer;
import interviewer.inw.assessment.SnippetVerifier.Status;
import interviewer.inw.assessment.SnippetVerifier.Verdict;
import interviewer.inw.grading.CodeRunner;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Runs real snippets with the real code runner. */
class SnippetVerifierTest {

    private static final String PREDICT = "predict the output";
    private static final String TRACE = "trace a value";
    private static final String OUTCOME = "compile or run outcome";

    private static final String SUM = """
            int[] values = {1, 2, 3};
            int sum = 0;
            for (int value : values) {
                sum += value;
            }
            System.out.println(sum);
            """;

    private final SnippetVerifier verifier = new SnippetVerifier(new CodeRunner());

    @Test
    void theRightOutputMatches() {
        Verdict verdict = verifier.verify(PREDICT, question(SUM, "6", "5", "3", "123"));

        assertThat(verdict.status()).isEqualTo(Status.MATCH);
        assertThat(verdict.actual()).isEqualTo("6");
    }

    @Test
    void anOutputThatEqualsAWrongAnswerIsAMismatch() {
        Verdict verdict = verifier.verify(PREDICT, question(SUM, "It prints 5", "3", "It prints 6", "123"));

        assertThat(verdict.status()).isEqualTo(Status.MISMATCH);
        assertThat(verdict.wrongAnswerIndex()).isEqualTo(1);
        assertThat(verdict.problem()).isEqualTo("the correct answer is wrong: running this code prints \"6\"");
        assertThat(verdict.explanation()).isEqualTo("Running this code prints: 6.");
    }

    @Test
    void aDescriptiveAnswerIsSkippedNotFlagged() {
        String code = "for (int i = 1; i <= 3; i++) {\n    System.out.println(i);\n}";

        Verdict verdict = verifier.verify(PREDICT, question(code, "It prints the numbers from 1 to 3 in order",
                "It prints the numbers from 3 down to 1", "It prints nothing", "It prints 1 forever"));

        assertThat(verdict.status()).isEqualTo(Status.SKIPPED);
    }

    @Test
    void multiLineOutputComparesWithAnAnswerOnOneLine() {
        String code = "for (int i = 1; i <= 3; i++) {\n    System.out.println(i);\n}";

        assertThat(verifier.verify(PREDICT, question(code, "1 2 3", "3 2 1", "1 2", "0 1 2")).status())
                .isEqualTo(Status.MATCH);
    }

    @Test
    void traceAValueAlsoAcceptsTheLastPrintedLine() {
        String code = """
                int total = 0;
                for (int i = 1; i <= 3; i++) {
                    total += i;
                    System.out.println(total);
                }
                """;

        assertThat(verifier.verify(TRACE, question(code, "6", "3", "10", "1")).status()).isEqualTo(Status.MATCH);
        Verdict wrong = verifier.verify(TRACE, asked("What is total after the loop?", code, "10", "6", "3", "1"));
        assertThat(wrong.status()).isEqualTo(Status.MISMATCH);
        assertThat(wrong.wrongAnswerIndex()).isZero();
    }

    @Test
    void traceAValueDoesNotFlagWhenThePrintedValueIsNotTheOneAskedFor() {
        String code = """
                int total = 0;
                int count = 0;
                for (int i = 1; i <= 3; i++) {
                    total += i;
                    count++;
                }
                System.out.println(count);
                """;

        // It prints count (3), but the question asks for total (6): the distractor 3 proves nothing.
        assertThat(verifier.verify(TRACE, asked("What is total after the loop?", code, "5", "3", "4", "7"))
                .status()).isEqualTo(Status.SKIPPED);
        // A key equal to what is printed still matches.
        assertThat(verifier.verify(TRACE, asked("What is total after the loop?", code, "3", "6", "4", "7"))
                .status()).isEqualTo(Status.MATCH);
    }

    @Test
    void aKeyThatDescribesTheCrashInWordsIsSkipped() {
        Verdict verdict = verifier.verify(PREDICT, question("int a = 0;\nSystem.out.println(10 / a);",
                "Throws an exception at runtime", "0", "10", "Infinity"));

        assertThat(verdict.status()).isEqualTo(Status.SKIPPED);
    }

    @Test
    void aKeyNamingASuperclassOfTheThrownExceptionMatches() {
        String code = "int[] a = new int[1];\nSystem.out.println(a[2]);";

        assertThat(verifier.verify(OUTCOME, question(code, "Throws IndexOutOfBoundsException", "Prints 0",
                "Compilation error", "Throws NullPointerException")).status()).isEqualTo(Status.MATCH);
        assertThat(verifier.verify(PREDICT, question(code, "It throws IndexOutOfBoundsException", "0", "null",
                "2")).status()).isEqualTo(Status.MATCH);
    }

    @Test
    void anExceptionNameThatCannotBeLookedUpNeedsAWrongAnswerNamingTheThrownOne() {
        String code = "int a = 0;\nSystem.out.println(5 / a);";

        assertThat(verifier.verify(OUTCOME, question(code, "Throws DivisionByZeroException", "Prints 0",
                "Compilation error", "Prints Infinity")).status()).isEqualTo(Status.SKIPPED);
        Verdict named = verifier.verify(OUTCOME, question(code, "Throws DivisionByZeroException",
                "Throws ArithmeticException", "Prints 0", "Compilation error"));
        assertThat(named.status()).isEqualTo(Status.MISMATCH);
        assertThat(named.wrongAnswerIndex()).isZero();
    }

    @Test
    void aWrappedSnippetThatCompilesDoesNotRefuteACompileErrorKey() {
        // As shown, the statement needs a method that declares the exception; our wrapper's main does.
        Verdict verdict = verifier.verify(OUTCOME, question("throw new Exception(\"x\");",
                "Compilation error: unreported exception", "Throws Exception", "Prints x", "Throws RuntimeException"));

        assertThat(verdict.status()).isEqualTo(Status.SKIPPED);
    }

    @Test
    void aKeyAboutImportsIsNotRefutedEvenForAWholeClass() {
        String code = """
                class Main {
                    public static void main(String[] args) {
                        List<Integer> values = new ArrayList<>();
                        System.out.println(values.size());
                    }
                }
                """;

        assertThat(verifier.verify(OUTCOME, question(code, "Compilation error: List is not imported", "Prints 0",
                "Prints 1", "Throws NullPointerException")).status()).isEqualTo(Status.SKIPPED);
    }

    @Test
    void aCompileErrorFromWrappingStatementsIsSkipped() {
        String code = "private int count = 0;\ncount++;\nSystem.out.println(count);";
        Verdict verdict = verifier.verify(OUTCOME, question(code,
                "Prints 1", "Prints 0", "Compilation error", "Throws IllegalStateException"));

        assertThat(verdict.status()).isEqualTo(Status.SKIPPED);
    }

    @Test
    void aHedgedKeyIsSkipped() {
        String code = "Set<String> names = new HashSet<>(List.of(\"b\", \"a\", \"c\"));\nSystem.out.println(names);";

        assertThat(verifier.verify(PREDICT, question(code, "The order is not guaranteed", "[a, b, c]", "[b, a, c]",
                "[c, b, a]")).status()).isEqualTo(Status.SKIPPED);
    }

    @Test
    void aCrashWhileTheAnswerNamesNoExceptionIsAMismatch() {
        Verdict verdict = verifier.verify(PREDICT, question("int a = 0;\nSystem.out.println(10 / a);",
                "0", "10", "Infinity", "NaN"));

        assertThat(verdict.status()).isEqualTo(Status.MISMATCH);
        assertThat(verdict.problem()).isEqualTo("the correct answer is wrong: this code throws ArithmeticException");
        assertThat(verdict.wrongAnswerIndex()).isEqualTo(-1);
    }

    @Test
    void aGenuineCompileErrorMatchesACompileErrorAnswer() {
        String code = "final int x = 1;\nx = 2;\nSystem.out.println(x);";

        assertThat(verifier.verify(OUTCOME, question(code, "Compilation error", "Prints 2", "Prints 1",
                "Throws IllegalStateException")).status()).isEqualTo(Status.MATCH);

        Verdict wrong = verifier.verify(OUTCOME, question(code, "Prints 2", "Compilation error", "Prints 1",
                "Throws IllegalStateException"));
        assertThat(wrong.status()).isEqualTo(Status.MISMATCH);
        assertThat(wrong.wrongAnswerIndex()).isZero();
        assertThat(wrong.problem()).startsWith("the correct answer is wrong: this code does not compile (")
                .contains("final variable x").hasSizeLessThanOrEqualTo(200);
    }

    @Test
    void codeThatCompilesWhileTheAnswerSaysCompileErrorIsAMismatch() {
        String code = """
                class Main {
                    public static void main(String[] args) {
                        int x = 1;
                        System.out.println(x + 1);
                    }
                }
                """;
        Verdict verdict = verifier.verify(OUTCOME, question(code,
                "Compilation error", "Prints 2", "Prints 11", "Throws ArithmeticException"));

        assertThat(verdict.status()).isEqualTo(Status.MISMATCH);
        assertThat(verdict.problem()).isEqualTo("the correct answer is wrong: this code compiles and runs");
        assertThat(verdict.wrongAnswerIndex()).isZero();
    }

    @Test
    void aDifferentExceptionIsAMismatch() {
        Verdict verdict = verifier.verify(OUTCOME, question("int a = 0;\nSystem.out.println(5 / a);",
                "Throws NullPointerException", "Throws ArithmeticException", "Prints 0", "Compilation error"));

        assertThat(verdict.status()).isEqualTo(Status.MISMATCH);
        assertThat(verdict.problem()).isEqualTo("the correct answer is wrong: this code throws ArithmeticException");
        assertThat(verdict.wrongAnswerIndex()).isZero();
        assertThat(verdict.explanation()).isEqualTo("Running this code throws ArithmeticException.");
    }

    @Test
    void aCompileErrorFromMissingContextIsSkipped() {
        // "orders" is defined somewhere the snippet does not show.
        Verdict verdict = verifier.verify(OUTCOME, question("System.out.println(orders.size());",
                "Prints 3", "Prints 0", "Throws NullPointerException", "Compilation error"));

        assertThat(verdict.status()).isEqualTo(Status.SKIPPED);
        assertThat(verifier.verify(PREDICT, question("System.out.println(orders.size());", "3", "0", "1", "2"))
                .status()).isEqualTo(Status.SKIPPED);
    }

    @Test
    void anEndlessLoopIsSkipped() {
        assertThat(verifier.verify(PREDICT, question("while (true) { }", "Nothing", "1", "2", "3")).status())
                .isEqualTo(Status.SKIPPED);
    }

    @Test
    void threadsAndOtherKindsAreSkippedWithoutRunning() {
        assertThat(verifier.verify(PREDICT, question("new Thread(() -> System.out.println(1)).start();",
                "1", "0", "2", "3")).status()).isEqualTo(Status.SKIPPED);
        assertThat(verifier.verify("find the bug", question(SUM, "5", "6", "3", "123")).status())
                .isEqualTo(Status.SKIPPED);
        assertThat(new SnippetVerifier(null).verify(PREDICT, question(SUM, "5", "6", "3", "123")).status())
                .isEqualTo(Status.SKIPPED);
    }

    @Test
    void identityHashesAreSkipped() {
        assertThat(verifier.verify(PREDICT, question("System.out.println(new int[0]);", "[I@1b6d3586", "[]",
                "null", "0")).status()).isEqualTo(Status.SKIPPED);
    }

    private static LlmMultipleChoice question(String code, String correct, String... wrong) {
        return asked("What happens?", code, correct, wrong);
    }

    private static LlmMultipleChoice asked(String questionText, String code, String correct, String... wrong) {
        List<LlmWrongAnswer> wrongAnswers = Arrays.stream(wrong).map(w -> new LlmWrongAnswer("m", w)).toList();
        return new LlmMultipleChoice("Java Language", PREDICT, null, code, questionText, correct, wrongAnswers,
                "Because.");
    }
}
