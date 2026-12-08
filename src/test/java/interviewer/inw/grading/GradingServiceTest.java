package interviewer.inw.grading;

import interviewer.inw.assessment.GeneratedAssessment.ClassicQuestion;
import interviewer.inw.assessment.GeneratedAssessment.CodingQuestion;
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

/** Coding and classic grading with the real code runner and a fake LLM. */
class GradingServiceTest {

    private static final String STARTER = """
            import java.util.Scanner;

            public class Main {
                static int solve(int a, int b) {
                    // TODO
                    return 0;
                }

                public static void main(String[] args) {
                    Scanner in = new Scanner(System.in);
                    System.out.println(solve(in.nextInt(), in.nextInt()));
                }
            }
            """;
    private static final String CORRECT = STARTER.replace("return 0;", "return a + b;");
    private static final String WRONG = STARTER.replace("return 0;", "return a * b;");
    private static final String BROKEN = STARTER.replace("return 0;", "return a + c;");

    private static final List<TestCase> TESTS = List.of(
            new TestCase("1 2", "3"), new TestCase("5 5", "10"), new TestCase("-4 4", "0"));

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
        assertThat(llm.lastPrompt()).contains("3 of 3 tests passed.");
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
        assertThat(llm.lastPrompt()).doesNotContain("-4 4");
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
        llm.failure = new LlmException("LM Studio is not running");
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

    private static final ClassicQuestion CLASSIC = new ClassicQuestion(
            "You are a senior engineer at Northwind Pay. The CTO wants the payment monolith split into "
                    + "microservices before Black Friday, eight weeks away.",
            "What would you recommend, and how would you reduce the risk?",
            List.of("Point one", "Point two", "Point three", "Point four"));

    @Test
    void aPastedQuestionScoresZeroWithoutCallingTheModel() {
        AnswerEvaluation evaluation = new AnswerEvaluation(AnswerType.CLASSIC,
                CLASSIC.scenario() + "\n" + CLASSIC.question());

        service.gradeClassic(evaluation, CLASSIC);

        assertThat(evaluation.getStatus()).isEqualTo(GradingStatus.DONE);
        assertThat(evaluation.getScore()).isZero();
        assertThat(evaluation.getFeedback()).startsWith("Your answer repeats the question");
        assertThat(llm.prompts).isEmpty();
    }

    @Test
    void copiedPassagesAreHiddenFromTheGrader() {
        llm.review = new GradingService.ClassicGrade(List.of(
                new GradingService.PointCheck("yes"), new GradingService.PointCheck("partly"),
                new GradingService.PointCheck("no"), new GradingService.PointCheck("no")), "Some good ideas.");
        String answer = "The CTO wants the payment monolith split into microservices before Black Friday. I would "
                + "not do that now: freeze risky changes, add monitoring and load tests, and extract one service "
                + "after the peak, behind a feature flag so it can be rolled back.";
        AnswerEvaluation evaluation = new AnswerEvaluation(AnswerType.CLASSIC, answer);

        service.gradeClassic(evaluation, CLASSIC);

        assertThat(evaluation.getScore()).isEqualTo(38);
        String prompt = llm.lastPrompt();
        String answerBlock = prompt.substring(prompt.indexOf("<answer>"), prompt.indexOf("</answer>"));
        assertThat(answerBlock)
                .startsWith("<answer>\n" + CopiedText.MARKER + ". I would not do that now")
                .doesNotContain("The CTO wants the payment monolith split");
    }

    private AnswerEvaluation grade(String code, List<TestCase> tests) {
        AnswerEvaluation evaluation = new AnswerEvaluation(AnswerType.CODING, code);
        service.gradeCoding(evaluation, new CodingQuestion("Sum", "You build a calculator.", "Print a + b.", "1 2", "3",
                "|a|, |b| <= 100", STARTER, CORRECT, tests));
        return evaluation;
    }

    private static final class FakeLlm extends LlmClient {

        final List<Prompt> prompts = new ArrayList<>();
        /** The model's answer: a CodeReview or a ClassicGrade. */
        Object review;
        LlmException failure;

        FakeLlm() {
            super("http://localhost:1", "test-model", "");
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
