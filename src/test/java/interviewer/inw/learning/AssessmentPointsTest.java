package interviewer.inw.learning;

import interviewer.inw.assessment.Seniority;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class AssessmentPointsTest {

    @Test
    void tenQuestionsAndTwoCodingAnswersMakeOneHundredPoints() {
        assertThat(AssessmentPoints.multipleChoice(7)).isEqualTo(28);
        assertThat(AssessmentPoints.multipleChoiceMax(10)).isEqualTo(40);
        assertThat(AssessmentPoints.CODING_MAX).isEqualTo(30);
        assertThat(AssessmentPoints.max(10)).isEqualTo(100);
    }

    @Test
    void theCodingScoreIsScaledToThirtyAndRounded() {
        assertThat(AssessmentPoints.coding(100)).isEqualTo(30);
        assertThat(AssessmentPoints.coding(80)).isEqualTo(24);
        assertThat(AssessmentPoints.coding(45)).isEqualTo(14); // 13.5 rounded
        assertThat(AssessmentPoints.coding(0)).isZero();
        assertThat(AssessmentPoints.coding(120)).isEqualTo(30);
    }

    @Test
    void aResultHasATotalOnlyOnceBothCodingAnswersAreGraded() {
        AssessmentResult result = result(7);
        AnswerEvaluation first = new AnswerEvaluation(AnswerType.CODING, "code");
        AnswerEvaluation second = new AnswerEvaluation(AnswerType.SECOND_CODING, "more code");
        result.addEvaluation(first);
        result.addEvaluation(second);

        assertThat(AssessmentPoints.total(result)).as("both pending").isNull();

        first.completeCoding(80, "Good.", 8, 10, 8);
        assertThat(AssessmentPoints.total(result)).as("second pending").isNull();
        assertThat(AssessmentPoints.coding(result, first)).isEqualTo(24);

        second.completeCoding(50, "Half.", 5, 10, 5);
        assertThat(AssessmentPoints.total(result)).isEqualTo(28 + 24 + 15);
    }

    @Test
    void aCodingAnswerThatCouldNotBeGradedGivesNoTotal() {
        AssessmentResult result = result(10);
        AnswerEvaluation first = new AnswerEvaluation(AnswerType.CODING, "code");
        AnswerEvaluation second = new AnswerEvaluation(AnswerType.SECOND_CODING, "more code");
        result.addEvaluation(first);
        result.addEvaluation(second);
        first.completeCoding(100, "Perfect.", 10, 10, 10);
        second.fail();

        assertThat(AssessmentPoints.total(result)).isNull();
        assertThat(AssessmentPoints.total(result(10))).as("older result without coding grading").isNull();
    }

    @Test
    void anOlderResultWithOneCodingAnswerKeepsItsOldWeights() {
        AssessmentResult result = result(7);
        AnswerEvaluation coding = new AnswerEvaluation(AnswerType.CODING, "code");
        result.addEvaluation(coding);
        coding.completeCoding(80, "Good.", 8, 10, 8);

        // 5 per question and up to 50 for the single coding answer.
        assertThat(AssessmentPoints.codingMax(result)).isEqualTo(50);
        assertThat(AssessmentPoints.total(result)).isEqualTo(35 + 40);
    }

    private static AssessmentResult result(int correct) {
        return new AssessmentResult(null, Seniority.MID, correct, 10, Instant.now());
    }
}
