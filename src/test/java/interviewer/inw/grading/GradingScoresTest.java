package interviewer.inw.grading;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class GradingScoresTest {

    @Test
    void codingWithTestsWeighsTestsEightyAndQualityTwenty() {
        assertThat(GradingScores.coding(6, 6, 10)).isEqualTo(100);
        assertThat(GradingScores.coding(3, 6, 5)).isEqualTo(50);
        assertThat(GradingScores.coding(0, 6, 3)).isEqualTo(6);
        assertThat(GradingScores.coding(2, 3, 7)).isEqualTo(53 + 14);
    }

    @Test
    void codingWithoutTestsUsesTheQualityRatingOnly() {
        assertThat(GradingScores.coding(null, null, 7)).isEqualTo(70);
        assertThat(GradingScores.coding(0, 0, 4)).isEqualTo(40);
    }

    @Test
    void testsOnlyScoreIsThePassedShare() {
        assertThat(GradingScores.testsOnly(3, 4)).isEqualTo(75);
        assertThat(GradingScores.testsOnly(2, 3)).isEqualTo(67);
        assertThat(GradingScores.testsOnly(5, 4)).isEqualTo(100);
        assertThat(GradingScores.testsOnly(0, 0)).isZero();
    }

    @Test
    void codingClampsOutOfRangeValues() {
        assertThat(GradingScores.coding(9, 6, 15)).isEqualTo(100);
        assertThat(GradingScores.coding(-1, 6, -3)).isZero();
    }
}
