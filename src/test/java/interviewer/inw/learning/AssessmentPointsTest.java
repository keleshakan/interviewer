package interviewer.inw.learning;

import interviewer.inw.assessment.Seniority;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AssessmentPointsTest {

    private static final Instant NOW = Instant.parse("2026-12-21T10:00:00Z");

    @Test
    void tenQuestionsAReviewAndADesignMakeOneHundredPoints() {
        assertThat(AssessmentPoints.multipleChoice(7)).isEqualTo(28);
        assertThat(AssessmentPoints.multipleChoiceMax(10)).isEqualTo(40);
        assertThat(AssessmentPoints.ANSWER_MAX).isEqualTo(30);
        assertThat(AssessmentPoints.max(10)).isEqualTo(100);
    }

    @Test
    void theGradingScoreIsScaledToThirtyAndRounded() {
        assertThat(AssessmentPoints.answer(100)).isEqualTo(30);
        assertThat(AssessmentPoints.answer(80)).isEqualTo(24);
        assertThat(AssessmentPoints.answer(45)).isEqualTo(14); // 13.5 rounded
        assertThat(AssessmentPoints.answer(0)).isZero();
        assertThat(AssessmentPoints.answer(120)).isEqualTo(30);
    }

    @Test
    void aResultHasATotalOnlyOnceTheReviewAndTheDesignAreGraded() {
        AssessmentResult result = result(7);
        AnswerEvaluation review = new AnswerEvaluation(AnswerType.CODE_REVIEW, "review");
        AnswerEvaluation design = new AnswerEvaluation(AnswerType.DESIGN, "design");
        result.addEvaluation(review);
        result.addEvaluation(design);

        assertThat(AssessmentPoints.gradedTypes(result)).containsExactly(AnswerType.CODE_REVIEW, AnswerType.DESIGN);
        assertThat(AssessmentPoints.total(result)).as("both pending").isNull();

        review.completeOpen(80, "Good.", "[]", NOW);
        assertThat(AssessmentPoints.total(result)).as("design pending").isNull();
        assertThat(AssessmentPoints.answer(result, review)).isEqualTo(24);

        design.completeOpen(50, "Half.", "[]", NOW);
        assertThat(AssessmentPoints.total(result)).isEqualTo(28 + 24 + 15);
    }

    @Test
    void anAnswerThatCouldNotBeGradedGivesNoTotal() {
        AssessmentResult result = result(10);
        AnswerEvaluation review = new AnswerEvaluation(AnswerType.CODE_REVIEW, "review");
        AnswerEvaluation design = new AnswerEvaluation(AnswerType.DESIGN, "design");
        result.addEvaluation(review);
        result.addEvaluation(design);
        review.completeOpen(100, "Perfect.", "[]", NOW);
        design.fail(NOW);

        assertThat(AssessmentPoints.total(result)).isNull();
        assertThat(AssessmentPoints.total(result(10))).as("older result without graded answers").isNull();
    }

    @Test
    void anOlderResultWithTwoCodingAnswersKeepsItsWeights() {
        AssessmentResult result = result(7);
        AnswerEvaluation first = new AnswerEvaluation(AnswerType.CODING, "code");
        AnswerEvaluation second = new AnswerEvaluation(AnswerType.SECOND_CODING, "more code");
        result.addEvaluation(first);
        result.addEvaluation(second);
        first.complete(80, "Good.", NOW);
        second.complete(50, "Half.", NOW);

        assertThat(AssessmentPoints.gradedTypes(result)).containsExactly(AnswerType.CODING, AnswerType.SECOND_CODING);
        assertThat(AssessmentPoints.answerMax(result)).isEqualTo(30);
        assertThat(AssessmentPoints.total(result)).isEqualTo(28 + 24 + 15);
    }

    @Test
    void anOlderResultWithOneCodingAnswerKeepsItsOldWeights() {
        AssessmentResult result = result(7);
        AnswerEvaluation coding = new AnswerEvaluation(AnswerType.CODING, "code");
        result.addEvaluation(coding);
        coding.complete(80, "Good.", NOW);

        // 5 per question and up to 50 for the single coding answer.
        assertThat(AssessmentPoints.gradedTypes(result)).isEqualTo(List.of(AnswerType.CODING));
        assertThat(AssessmentPoints.answerMax(result)).isEqualTo(50);
        assertThat(AssessmentPoints.total(result)).isEqualTo(35 + 40);
    }

    @Test
    void aResultWithoutGradedAnswerRowsGetsNoCodingWeights() {
        AssessmentResult none = result(7);
        AssessmentResult classicOnly = result(7);
        classicOnly.addEvaluation(new AnswerEvaluation(AnswerType.CLASSIC, "classic"));

        for (AssessmentResult result : List.of(none, classicOnly)) {
            assertThat(AssessmentPoints.hasGradedAnswers(result)).isFalse();
            assertThat(AssessmentPoints.perQuestion(result)).isEqualTo(4);
        }
        AssessmentResult oldest = result(7);
        oldest.addEvaluation(new AnswerEvaluation(AnswerType.CODING, "code"));
        assertThat(AssessmentPoints.perQuestion(oldest)).isEqualTo(5);
    }

    private static AssessmentResult result(int correct) {
        return new AssessmentResult(null, Seniority.MID, correct, 10, Instant.now());
    }
}
