package interviewer.inw.grading;

import interviewer.inw.grading.GradedItem.Verdict;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class GradingScoresTest {

    private static GradedItem item(int weight, Verdict verdict) {
        return new GradedItem(null, "point", null, weight, verdict, null);
    }

    @Test
    void everyPointCoveredGivesFullMarksAndNoneGivesZero() {
        assertThat(GradingScores.open(List.of(item(1, Verdict.COVERED), item(1, Verdict.COVERED)))).isEqualTo(100);
        assertThat(GradingScores.open(List.of(item(1, Verdict.MISSED), item(1, Verdict.MISSED)))).isZero();
    }

    @Test
    void theShareOfAVerdictIsTheOnePlaceThePartialShareIsKnown() {
        assertThat(GradingScores.share(Verdict.COVERED)).isEqualTo(1.0);
        assertThat(GradingScores.share(Verdict.PARTIAL)).isEqualTo(GradingScores.PARTIAL_SHARE).isEqualTo(0.6);
        assertThat(GradingScores.share(Verdict.MISSED)).isZero();
    }

    @Test
    void aPartlyCoveredPointEarnsSixtyPercentOfItsWeight() {
        assertThat(GradingScores.open(List.of(item(1, Verdict.PARTIAL)))).isEqualTo(60);
        // 1 + 0.6 + 0 of 3 issues.
        assertThat(GradingScores.open(List.of(item(1, Verdict.COVERED), item(1, Verdict.PARTIAL),
                item(1, Verdict.MISSED)))).isEqualTo(53);
    }

    @Test
    void heavierPointsCountMore() {
        // 3 of 4 weight covered.
        assertThat(GradingScores.open(List.of(item(3, Verdict.COVERED), item(1, Verdict.MISSED)))).isEqualTo(75);
        assertThat(GradingScores.open(List.of(item(1, Verdict.COVERED), item(3, Verdict.MISSED)))).isEqualTo(25);
    }

    @Test
    void aWeightBelowOneCountsAsOneAndNoPointsScoreZero() {
        assertThat(GradingScores.open(List.of(item(0, Verdict.COVERED), item(1, Verdict.MISSED)))).isEqualTo(50);
        assertThat(GradingScores.open(List.of())).isZero();
    }
}
