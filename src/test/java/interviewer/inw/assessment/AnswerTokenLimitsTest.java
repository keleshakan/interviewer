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
    void eachGroupCallIsSmallerThanTheOldSingleCallAndStoriesAreTheLargest() {
        int stories = AssessmentGenerator.groupTokens(AssessmentGenerator.Group.STORY, AssessmentSchema.STORY_QUESTIONS);
        int code = AssessmentGenerator.groupTokens(AssessmentGenerator.Group.CODE, AssessmentSchema.CODE_QUESTIONS);
        int concepts = AssessmentGenerator.groupTokens(AssessmentGenerator.Group.CONCEPT,
                AssessmentSchema.CONCEPT_QUESTIONS);

        assertThat(stories).isEqualTo(7000).isGreaterThan(code).isLessThan(AssessmentGenerator.multipleChoiceTokens(10));
        assertThat(code).isEqualTo(6400).isGreaterThan(concepts);
        assertThat(concepts).isEqualTo(5000);
    }

    @Test
    void everyGroupCallFitsLongQuestions() {
        assertThat(AssessmentGenerator.groupTokens(AssessmentGenerator.Group.STORY, AssessmentSchema.STORY_QUESTIONS))
                .isGreaterThanOrEqualTo(AssessmentSchema.STORY_QUESTIONS * LONG_QUESTION_TOKENS);
        assertThat(AssessmentGenerator.groupTokens(AssessmentGenerator.Group.CODE, AssessmentSchema.CODE_QUESTIONS))
                .isGreaterThanOrEqualTo(AssessmentSchema.CODE_QUESTIONS * LONG_QUESTION_TOKENS);
        assertThat(AssessmentGenerator.groupTokens(AssessmentGenerator.Group.CONCEPT,
                AssessmentSchema.CONCEPT_QUESTIONS))
                .isGreaterThanOrEqualTo(AssessmentSchema.CONCEPT_QUESTIONS * LONG_QUESTION_TOKENS);
    }

    @Test
    void theRetryOfEveryGroupStaysWithinTheCap() {
        for (AssessmentGenerator.Group group : AssessmentGenerator.Group.values()) {
            assertThat(AssessmentGenerator.groupTokens(group, 4) * 2).isLessThanOrEqualTo(LlmClient.MAX_RETRY_TOKENS);
        }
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
    void theCodeReviewCallFitsALongClassAndTheRetriesStayWithinTheCap() {
        // About 7,000 characters of code (2,000 tokens) plus the issues and their fixes.
        assertThat(AssessmentGenerator.MAX_CODE_REVIEW_TOKENS).isGreaterThanOrEqualTo(4000);
        assertThat(AssessmentGenerator.MAX_CODE_REVIEW_TOKENS * 2).isLessThanOrEqualTo(LlmClient.MAX_RETRY_TOKENS);
        assertThat(AssessmentGenerator.MAX_DESIGN_TOKENS * 2).isLessThanOrEqualTo(LlmClient.MAX_RETRY_TOKENS);
        assertThat(AssessmentGenerator.multipleChoiceTokens(10) * 2).isLessThanOrEqualTo(LlmClient.MAX_RETRY_TOKENS);
    }
}
