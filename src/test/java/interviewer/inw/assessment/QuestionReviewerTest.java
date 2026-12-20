package interviewer.inw.assessment;

import interviewer.inw.assessment.AssessmentGenerator.LlmMultipleChoice;
import interviewer.inw.assessment.AssessmentGenerator.LlmWrongAnswer;
import interviewer.inw.assessment.QuestionReviewer.LlmReview;
import interviewer.inw.assessment.QuestionReviewer.LlmReviews;
import interviewer.inw.llm.LlmClient;
import interviewer.inw.llm.LlmException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

class QuestionReviewerTest {

    private static final List<String> OPTIONS = List.of("7", "10", "8", "9");

    @Test
    void agreeingWithTheIntendedAnswerFlagsNothing() {
        assertThat(QuestionReviewer.flags(new LlmReview("x is 10", "B", List.of(), false, false), OPTIONS, "10")).isEmpty();
    }

    @Test
    void aDifferentBlindAnswerIsFlaggedWithTheChosenText() {
        assertThat(QuestionReviewer.flags(new LlmReview("x is 8", "C", List.of(), false, false), OPTIONS, "10"))
                .containsExactly("a reviewer who solved it chose \"8\" instead of the intended answer, so the "
                        + "intended answer may be wrong or the question unclear");
    }

    @Test
    void unrelatedOptionsAndAmbiguityAreFlagged() {
        List<String> flags = QuestionReviewer.flags(
                new LlmReview("x is 10", "B", List.of("D", "A", "D", "Z"), false, true), OPTIONS, "10");

        assertThat(flags).containsExactly("these answers do not answer the question: \"9\", \"7\"",
                "the right answer is easy to guess, because it is the only one that fits the question; every wrong "
                        + "answer must be a plausible answer to this same question, about the same subject",
                "more than one answer can be defended as correct");
    }

    @Test
    void aGiveawayIsFlaggedButOneUnrelatedOptionAloneIsNot() {
        assertThat(QuestionReviewer.flags(new LlmReview("x is 10", "B", List.of(), true, false), OPTIONS, "10"))
                .singleElement().asString().startsWith("the right answer is easy to guess");
        assertThat(QuestionReviewer.flags(new LlmReview("x is 10", "B", List.of("A"), null, null), OPTIONS, "10"))
                .containsExactly("these answers do not answer the question: \"7\"");
    }

    @Test
    void theReviewerSeesTheOptionsWithoutTheMarkAndAnswersAreMappedBack() {
        // The fake reviewer always picks the option "correct-2" by its letter, flags question 2 as ambiguous.
        FakeLlm llm = new FakeLlm(prompt -> {
            List<LlmReview> reviews = new ArrayList<>();
            for (int i = 1; i <= 3; i++) {
                reviews.add(new LlmReview("r", letterOf(prompt.user(), i, "correct-" + i), List.of(), false, i == 2));
            }
            return new LlmReviews(reviews);
        });

        List<List<String>> flags = new QuestionReviewer(llm).review(Seniority.MID,
                List.of(question(1), question(2), question(3)), new Random(3)).orElseThrow();

        assertThat(flags.get(0)).isEmpty();
        assertThat(flags.get(1)).containsExactly("more than one answer can be defended as correct");
        assertThat(flags.get(2)).isEmpty();
        String prompt = llm.prompts.getFirst().user();
        assertThat(prompt).contains("Question 2\n").contains("Question: Q2?").doesNotContain("thinks")
                .doesNotContain("Because");
        assertThat(llm.prompts.getFirst().schemaName()).isEqualTo("review");
    }

    @Test
    void aUsageLimitDuringTheReviewIsNotSwallowed() {
        List<LlmMultipleChoice> questions = List.of(question(1), question(2));
        QuestionReviewer reviewer = new QuestionReviewer(new FakeLlm(prompt -> {
            throw new interviewer.inw.llm.LlmUsageLimitException("limit");
        }));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> reviewer.review(Seniority.MID, questions, new Random(1)))
                .isInstanceOf(interviewer.inw.llm.LlmUsageLimitException.class);
    }

    @Test
    void aFailedOrIncompleteReviewIsReportedAsNotCompleted() {
        List<LlmMultipleChoice> questions = List.of(question(1), question(2));

        assertThat(new QuestionReviewer(new FakeLlm(prompt -> {
            throw new LlmException("down");
        })).review(Seniority.MID, questions, new Random(1))).isEmpty();
        assertThat(new QuestionReviewer(new FakeLlm(prompt -> new LlmReviews(
                List.of(new LlmReview("r", "A", List.of(), false, true))))).review(Seniority.MID, questions, new Random(1)))
                .isEmpty();
        assertThat(QuestionReviewer.noFlags(2)).containsExactly(List.of(), List.of());
    }

    /** The letter the review prompt shows {@code option} under, in question {@code number}. */
    static String letterOf(String prompt, int number, String option) {
        String question = prompt.substring(prompt.indexOf("\nQuestion " + number + "\n"));
        for (String line : question.lines().toList()) {
            if (line.matches("[A-D]\\) .*") && line.substring(3).equals(option)) {
                return line.substring(0, 1);
            }
        }
        throw new AssertionError("option not shown: " + option);
    }

    private static LlmMultipleChoice question(int number) {
        return new LlmMultipleChoice("Topic", "concept check", null, null, "Q" + number + "?", "correct-" + number, List.of(
                new LlmWrongAnswer("thinks a", "wrong-a-" + number),
                new LlmWrongAnswer("thinks b", "wrong-b-" + number),
                new LlmWrongAnswer("thinks c", "wrong-c-" + number)), "Because.");
    }

    static final class FakeLlm extends LlmClient {

        /** Called from several generation threads. */
        final List<Prompt> prompts = new java.util.concurrent.CopyOnWriteArrayList<>();
        private final Function<Prompt, Object> answer;

        FakeLlm(Function<Prompt, Object> answer) {
            super("claude", "test-model", java.time.Duration.ofSeconds(1));
            this.answer = answer;
        }

        @Override
        public <T> T chat(Prompt prompt, Class<T> type) {
            prompts.add(prompt);
            return type.cast(answer.apply(prompt));
        }
    }
}
