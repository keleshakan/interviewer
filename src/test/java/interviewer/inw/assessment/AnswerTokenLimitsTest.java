package interviewer.inw.assessment;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

import interviewer.inw.llm.LlmClient;

class AnswerTokenLimitsTest {

    /** A long senior question (story, snippet, explanation, four options) is about 1,200 tokens. */
    private static final int LONG_QUESTION_TOKENS = 1200;

    @Test
    void theFullMultipleChoiceCallFitsTenLongQuestions() {
        int questions = AssessmentSchema.STORY_QUESTIONS + AssessmentSchema.CODE_QUESTIONS
                + AssessmentSchema.CONCEPT_QUESTIONS;

        assertThat(AssessmentGenerator.multipleChoiceTokens(questions)).isGreaterThanOrEqualTo(questions * LONG_QUESTION_TOKENS);
    }

    @Test
    void aRewriteOfOneQuestionStillHasRoomForOneLongQuestion() {
        assertThat(AssessmentGenerator.multipleChoiceTokens(1)).isGreaterThanOrEqualTo(LONG_QUESTION_TOKENS);
    }

    @Test
    void theLimitsGrowWithTheNumberOfQuestions() {
        assertThat(AssessmentGenerator.multipleChoiceTokens(AssessmentGenerator.MAX_REWRITES))
                .isLessThan(AssessmentGenerator.multipleChoiceTokens(10));
    }

    @Test
    void theCodingCallFitsTwoLargeQuestionsAndTheRetryStaysWithinTheCap() {
        assertThat(AssessmentGenerator.MAX_CODING_TOKENS).isGreaterThanOrEqualTo(2 * 2250);
        assertThat(AssessmentGenerator.multipleChoiceTokens(10) * 2).isLessThanOrEqualTo(LlmClient.MAX_RETRY_TOKENS);
    }
}
