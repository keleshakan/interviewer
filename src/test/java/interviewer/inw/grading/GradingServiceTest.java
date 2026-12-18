package interviewer.inw.grading;

import interviewer.inw.assessment.GeneratedAssessment.CodingQuestion;
import interviewer.inw.assessment.GeneratedAssessment.Example;
import interviewer.inw.assessment.GeneratedAssessment.TestCase;
import interviewer.inw.learning.AnswerEvaluation;
import interviewer.inw.learning.AnswerType;
import interviewer.inw.learning.GradingStatus;
import interviewer.inw.llm.LlmClient;
import interviewer.inw.llm.LlmException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Coding grading with the real code runner and a fake LLM. */
class GradingServiceTest {

    private static final String STARTER = """
            class Solution {
                public int sum(int a, int b) {
                    // TODO
                    return 0;
                }
            }
            """;
    private static final String HARNESS = """
            public class Main {
                public static void main(String[] args) {
                    int a = Judge.readInt();
                    int b = Judge.readInt();
                    Judge.print(new Solution().sum(a, b));
                }
            }
            """;
    private static final String CORRECT = STARTER.replace("return 0;", "return a + b;");
    private static final String WRONG = STARTER.replace("return 0;", "return a * b;");
    private static final String BROKEN = STARTER.replace("return 0;", "return a + c;");

    private static final List<TestCase> TESTS = List.of(
            new TestCase("1\n2", "3"), new TestCase("5\n5", "10"), new TestCase("-4\n4", "0"));

    private final FakeLlm llm = new FakeLlm();
    private final GradingService service = new GradingService(llm, new CodeRunner(), null, null);

    @Test
    void aCorrectSolutionPassesAllTestsAndGetsTheReviewScore() {
        llm.review = new GradingService.CodeReview("Clean and correct.", 8);

        AnswerEvaluation evaluation = grade(CORRECT, TESTS);

        assertThat(evaluation.getStatus()).isEqualTo(GradingStatus.DONE);
        assertThat(evaluation.getTestsPassed()).isEqualTo(3);
        assertThat(evaluation.getTestsTotal()).isEqualTo(3);
        assertThat(evaluation.getQualityScore()).isEqualTo(8);
        assertThat(evaluation.getScore()).isEqualTo(80 + 16);
        assertThat(evaluation.getFeedback()).isEqualTo("Clean and correct.");
        assertThat(llm.lastPrompt()).contains("3 of 3 tests passed.")
                .contains("LeetCode-style problem (Easy): Sum").contains("Input:\n1\n2\nOutput: 3");
    }

    @Test
    void aWrongSolutionFailsTheTests() {
        llm.review = new GradingService.CodeReview("Multiplies instead of adding.", 3);

        AnswerEvaluation evaluation = grade(WRONG, TESTS);

        // 1 * 2, 5 * 5 and -4 * 4 are all wrong.
        assertThat(evaluation.getTestsPassed()).isZero();
        assertThat(evaluation.getScore()).isEqualTo(6);
        assertThat(llm.lastPrompt()).contains("0 of 3 tests passed. 3 printed a wrong answer.");
        // The hidden inputs never go into the prompt (and so never into the feedback).
        assertThat(llm.lastPrompt()).doesNotContain("-4\n4");
    }

    @Test
    void codeThatDoesNotCompileFailsEveryTest() {
        llm.review = new GradingService.CodeReview("Uses an undefined variable.", 2);

        AnswerEvaluation evaluation = grade(BROKEN, TESTS);

        assertThat(evaluation.getTestsPassed()).isZero();
        assertThat(evaluation.getTestsTotal()).isEqualTo(3);
        assertThat(llm.lastPrompt()).contains("does not compile").contains("cannot find symbol");
    }

    @Test
    void withoutTheReviewTheTestsAloneGiveTheScore() {
        llm.failure = new LlmException("Cannot reach the Claude API.");
        String crashesOnNegative = STARTER.replace("return 0;",
                "if (a < 0) throw new IllegalArgumentException(\"negative: \" + a); return a + b;");

        AnswerEvaluation evaluation = grade(crashesOnNegative, TESTS);

        assertThat(evaluation.getStatus()).isEqualTo(GradingStatus.DONE);
        assertThat(evaluation.getScore()).isEqualTo(67);
        assertThat(evaluation.getQualityScore()).isNull();
        assertThat(evaluation.getFeedback())
                .startsWith("2 of 3 tests passed. 1 crashed with an exception.")
                .contains("based on the tests only")
                // The exception message quotes the hidden input; the candidate must not see it.
                .doesNotContain("negative");
        assertThat(llm.lastPrompt()).contains("First error:").contains("negative: -4");
    }

    @Test
    void withoutTestsTheReviewAloneGivesTheScore() {
        llm.review = new GradingService.CodeReview("Looks right.", 7);

        AnswerEvaluation evaluation = grade(CORRECT, List.of());

        assertThat(evaluation.getScore()).isEqualTo(70);
        assertThat(evaluation.getTestsTotal()).isNull();
        assertThat(llm.lastPrompt()).contains("No automated tests were run.");
    }

    @Test
    void theUnchangedStarterCodeScoresZeroWithoutCallingTheModel() {
        AnswerEvaluation evaluation = grade(STARTER, TESTS);

        assertThat(evaluation.getScore()).isZero();
        assertThat(evaluation.getFeedback()).isEqualTo("No solution was submitted.");
        assertThat(llm.prompts).isEmpty();
    }

    @Test
    void codeUsingABlockedApiIsNotRunButStillReviewed() {
        CountingRunner runner = new CountingRunner();
        GradingService guarded = new GradingService(llm, runner, null, null);
        llm.review = new GradingService.CodeReview("Starts a process instead of adding.", 1);
        String evil = STARTER.replace("return 0;",
                "try { Runtime.getRuntime().exec(\"calc\"); } catch (Exception e) { } return a + b;");

        AnswerEvaluation evaluation = new AnswerEvaluation(AnswerType.CODING, evil);
        guarded.gradeCoding(evaluation, question(TESTS));

        assertThat(runner.executions).isZero();
        assertThat(evaluation.getStatus()).isEqualTo(GradingStatus.DONE);
        assertThat(evaluation.getTestsPassed()).isZero();
        assertThat(evaluation.getTestsTotal()).isEqualTo(3);
        assertThat(evaluation.getQualityScore()).isEqualTo(1);
        assertThat(llm.prompts).hasSize(1);
        assertThat(llm.lastPrompt()).contains("Your code uses a blocked API (Runtime.getRuntime, for starting "
                + "processes), so the tests were not run.");
    }

    private AnswerEvaluation grade(String code, List<TestCase> tests) {
        AnswerEvaluation evaluation = new AnswerEvaluation(AnswerType.CODING, code);
        service.gradeCoding(evaluation, question(tests));
        return evaluation;
    }

    private static CodingQuestion question(List<TestCase> tests) {
        return new CodingQuestion("Sum", "Easy", "Return a + b.", List.of("a", "b"),
                List.of(new Example("1\n2", "3")), "|a|, |b| <= 100", STARTER, HARNESS, CORRECT, tests);
    }

    /** The real runner, counting how often code is run. */
    private static final class CountingRunner extends CodeRunner {

        int executions;

        @Override
        public Execution execute(String source, List<String> inputs) {
            executions++;
            return super.execute(source, inputs);
        }
    }

    private static final class FakeLlm extends LlmClient {

        final List<Prompt> prompts = new ArrayList<>();
        /** The model's answer: a CodeReview. */
        Object review;
        LlmException failure;

        FakeLlm() {
            super("claude", "test-model", java.time.Duration.ofSeconds(1));
        }

        @Override
        public <T> T chat(Prompt prompt, Class<T> type) {
            prompts.add(prompt);
            if (failure != null) {
                throw failure;
            }
            return type.cast(review);
        }

        String lastPrompt() {
            return prompts.getLast().user();
        }
    }
}
