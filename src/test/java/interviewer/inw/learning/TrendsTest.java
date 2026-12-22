package interviewer.inw.learning;

import interviewer.inw.assessment.Seniority;
import interviewer.inw.learning.Trends.AttemptRow;
import interviewer.inw.learning.Trends.EvaluationRow;
import interviewer.inw.learning.Trends.ResultRow;
import interviewer.inw.learning.TrendsView.Direction;
import interviewer.inw.learning.TrendsView.TopicTrend;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TrendsTest {

    private static final Instant T0 = Instant.parse("2026-12-01T10:00:00Z");

    private static ResultRow result(long id, int day, int correct) {
        return new ResultRow(id, T0.plusSeconds(day * 86400L), Seniority.MID, correct, 10, null, null, null);
    }

    private static List<EvaluationRow> graded(long id, int review, int design) {
        return List.of(new EvaluationRow(id, AnswerType.CODE_REVIEW, GradingStatus.DONE, review),
                new EvaluationRow(id, AnswerType.DESIGN, GradingStatus.DONE, design));
    }

    private static AttemptRow attempt(long resultId, String topic, boolean correct) {
        return new AttemptRow(resultId, topic, correct);
    }

    /** One attempt per assessment for a topic, with the given outcomes in order; assessment ids 1..n. */
    private static List<AttemptRow> outcomes(String topic, boolean... correct) {
        List<AttemptRow> rows = new ArrayList<>();
        for (int i = 0; i < correct.length; i++) {
            rows.add(attempt(i + 1, topic, correct[i]));
        }
        return rows;
    }

    private static List<ResultRow> results(int count) {
        List<ResultRow> rows = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            rows.add(result(i, i, 5));
        }
        return rows;
    }

    private static boolean[] bits(String pattern) {
        boolean[] bits = new boolean[pattern.length()];
        for (int i = 0; i < bits.length; i++) {
            bits[i] = pattern.charAt(i) == '1';
        }
        return bits;
    }

    private static TopicTrend topicOf(String pattern) {
        TrendsView view = Trends.build(results(pattern.length()), List.of(), outcomes("T", bits(pattern)));
        return view.topics().getFirst();
    }

    @Test
    void noDataGivesEmptyListsAndNullAverages() {
        TrendsView view = Trends.build(List.of(), List.of(), List.of());

        assertThat(view.assessments()).isEmpty();
        assertThat(view.topics()).isEmpty();
        assertThat(view.averageSeconds()).isEqualTo(SectionSeconds.NONE);
    }

    @Test
    void oneAssessmentHasItsPointsAndNoTrend() {
        TrendsView view = Trends.build(List.of(result(1, 1, 7)), graded(1, 70, 50),
                List.of(attempt(1, "Streams", true)));

        TrendsView.AssessmentPoint point = view.assessments().getFirst();
        assertThat(point.mcPoints()).isEqualTo(28);
        assertThat(point.reviewPoints()).isEqualTo(21);
        assertThat(point.designPoints()).isEqualTo(15);
        assertThat(point.totalPoints()).isEqualTo(28 + 21 + 15);
        assertThat(point.level()).isEqualTo("MID");
        assertThat(view.topics()).hasSize(1);
        assertThat(view.topics().getFirst().trend()).isEqualTo(Direction.NONE);
        assertThat(view.topics().getFirst().series()).hasSize(1);
    }

    @Test
    void assessmentsAreOldestFirstAndCappedAtTheNewestThirty() {
        List<ResultRow> rows = new ArrayList<>(results(35));
        java.util.Collections.reverse(rows); // input order must not matter

        TrendsView view = Trends.build(rows, List.of(), List.of());

        assertThat(view.assessments()).hasSize(30);
        assertThat(view.assessments().getFirst().resultId()).isEqualTo(6L);
        assertThat(view.assessments().getLast().resultId()).isEqualTo(35L);
        assertThat(view.assessments()).extracting(TrendsView.AssessmentPoint::completedAt).isSorted();
    }

    @Test
    void equalTimestampsAreOrderedByIdAndFivePerQuestionAppliesToTheOldestLayout() {
        ResultRow a = new ResultRow(2L, T0, Seniority.MID, 6, 10, null, null, null);
        ResultRow b = new ResultRow(1L, T0, Seniority.MID, 6, 10, null, null, null);

        TrendsView view = Trends.build(List.of(a, b),
                List.of(new EvaluationRow(1L, AnswerType.CODING, GradingStatus.DONE, 100)), List.of());

        assertThat(view.assessments()).extracting(TrendsView.AssessmentPoint::resultId).containsExactly(1L, 2L);
        TrendsView.AssessmentPoint oldest = view.assessments().getFirst();
        assertThat(oldest.mcPoints()).isEqualTo(30);
        assertThat(oldest.totalPoints()).isEqualTo(30 + 50);
        assertThat(oldest.reviewPoints()).as("no review in the oldest layout").isNull();
        assertThat(oldest.designPoints()).isNull();
    }

    @Test
    void twoCodingResultHasNoReviewOrDesignPointsButKeepsItsTotal() {
        TrendsView view = Trends.build(List.of(result(1, 1, 7)),
                List.of(new EvaluationRow(1L, AnswerType.CODING, GradingStatus.DONE, 100),
                        new EvaluationRow(1L, AnswerType.SECOND_CODING, GradingStatus.DONE, 50)),
                List.of());

        TrendsView.AssessmentPoint point = view.assessments().getFirst();
        assertThat(point.reviewPoints()).isNull();
        assertThat(point.designPoints()).isNull();
        assertThat(point.totalPoints()).isEqualTo(28 + 30 + 15);
    }

    @Test
    void pendingFailedAndMissingAnswersGiveNullPoints() {
        TrendsView view = Trends.build(List.of(result(1, 1, 5), result(2, 2, 5), result(3, 3, 5)),
                List.of(new EvaluationRow(1L, AnswerType.CODE_REVIEW, GradingStatus.DONE, 100),
                        new EvaluationRow(1L, AnswerType.DESIGN, GradingStatus.PENDING, null),
                        new EvaluationRow(2L, AnswerType.CODE_REVIEW, GradingStatus.FAILED, null),
                        new EvaluationRow(2L, AnswerType.DESIGN, GradingStatus.DONE, 100),
                        new EvaluationRow(3L, AnswerType.CODE_REVIEW, GradingStatus.DONE, 100)),
                List.of());

        var points = view.assessments();
        assertThat(points.get(0).reviewPoints()).isEqualTo(30);
        assertThat(points.get(0).designPoints()).isNull();
        assertThat(points.get(0).totalPoints()).isNull();
        assertThat(points.get(1).reviewPoints()).isNull();
        assertThat(points.get(1).designPoints()).isEqualTo(30);
        assertThat(points.get(1).totalPoints()).isNull();
        assertThat(points.get(2).designPoints()).as("design row missing").isNull();
        assertThat(points.get(2).totalPoints()).isNull();
    }

    @Test
    void aResultWithoutEvaluationRowsHasMultipleChoicePointsOnlyAndNoTotal() {
        TrendsView view = Trends.build(List.of(result(1, 1, 7)), List.of(), List.of());

        TrendsView.AssessmentPoint point = view.assessments().getFirst();
        assertThat(point.mcPoints()).as("4 per question, not the oldest 5").isEqualTo(28);
        assertThat(point.reviewPoints()).isNull();
        assertThat(point.totalPoints()).isNull();
    }

    @Test
    void averagesIgnoreNullSecondsPerSection() {
        List<ResultRow> rows = List.of(
                new ResultRow(1L, T0, Seniority.MID, 5, 10, 900, null, 1200),
                new ResultRow(2L, T0.plusSeconds(1), Seniority.MID, 5, 10, 700, null, null),
                new ResultRow(3L, T0.plusSeconds(2), Seniority.MID, 5, 10, null, null, 1000));

        TrendsView view = Trends.build(rows, List.of(), List.of());

        assertThat(view.averageSeconds()).isEqualTo(new SectionSeconds(800, null, 1100));
        assertThat(view.assessments().getFirst().seconds()).isEqualTo(new SectionSeconds(900, null, 1200));
    }

    @Test
    void sevenAttemptsGiveNoTrendAndEightDo() {
        TopicTrend seven = topicOf("0000111");
        assertThat(seven.attempts()).isEqualTo(7);
        assertThat(seven.trend()).isEqualTo(Direction.NONE);
        assertThat(seven.earlierAccuracy()).isNull();
        assertThat(seven.recentAccuracy()).isNull();

        TopicTrend eight = topicOf("00011111");
        assertThat(eight.trend()).isEqualTo(Direction.UP);
        assertThat(eight.earlierAccuracy()).isEqualTo(0);
        assertThat(eight.recentAccuracy()).isEqualTo(100);
    }

    @Test
    void theTrendIsDecidedByTheLastFiveAgainstTheOnesBefore() {
        assertThat(topicOf("11100000").trend()).isEqualTo(Direction.DOWN);
        assertThat(topicOf("11111111").trend()).isEqualTo(Direction.FLAT);
    }

    @Test
    void theBoundariesAtPlusAndMinusFifteenPointsAreInclusive() {
        // earlier 20 attempts, recent 5: 13/20 = 65 % then 4/5 = 80 %: exactly +15.
        assertThat(topicOf("1111111111111" + "0000000" + "11110").recentAccuracy()).isEqualTo(80);
        assertThat(topicOf("1111111111111" + "0000000" + "11110").earlierAccuracy()).isEqualTo(65);
        assertThat(topicOf("1111111111111" + "0000000" + "11110").trend()).isEqualTo(Direction.UP);
        // 15/20 = 75 % then 3/5 = 60 %: exactly -15.
        assertThat(topicOf("111111111111111" + "00000" + "11100").trend()).isEqualTo(Direction.DOWN);
        // 14 points: 2/3 = 67 % then 4/5 = 80 % is +13; 14/20 = 70 % then 3/5 = 60 % is -10: both flat.
        assertThat(topicOf("110" + "11110").trend()).isEqualTo(Direction.FLAT);
        assertThat(topicOf("11111111111111" + "000000" + "11100").trend()).isEqualTo(Direction.FLAT);
    }

    @Test
    void theSeriesIsTheRunningAccuracyAfterEachAssessmentThatHadTheTopic() {
        // Assessment 1 and 3 hold Streams twice and once; assessment 2 does not hold it.
        List<AttemptRow> attempts = List.of(
                attempt(1, "Streams", true), attempt(1, "Streams", false),
                attempt(2, "Other", true),
                attempt(3, "Streams", true));

        TrendsView view = Trends.build(results(3), List.of(), attempts);

        TopicTrend streams = view.topics().stream().filter(t -> t.topic().equals("Streams")).findFirst().orElseThrow();
        assertThat(streams.series()).extracting(TrendsView.SeriesPoint::resultId).containsExactly(1L, 3L);
        assertThat(streams.series()).extracting(TrendsView.SeriesPoint::percent).containsExactly(50, 67);
        assertThat(streams.accuracy()).isEqualTo(67);
        assertThat(streams.attempts()).isEqualTo(3);
    }

    @Test
    void topicsAreWeakestFirstThenMostAttemptsFirst() {
        List<AttemptRow> attempts = List.of(
                attempt(1, "Strong", true), attempt(1, "Weak", false),
                attempt(2, "Strong", true), attempt(2, "Weak", false), attempt(2, "Tied", false),
                attempt(2, "Half", true), attempt(3, "Half", false));

        TrendsView view = Trends.build(results(3), List.of(), attempts);

        assertThat(view.topics()).extracting(TopicTrend::topic).containsExactly("Weak", "Tied", "Half", "Strong");
    }

    @Test
    void attemptsFollowTheAssessmentOrderEvenWhenGivenShuffled() {
        List<AttemptRow> shuffled = new ArrayList<>(outcomes("T", bits("00011111")));
        java.util.Collections.reverse(shuffled);

        TrendsView view = Trends.build(results(8), List.of(), shuffled);

        assertThat(view.topics().getFirst().trend()).isEqualTo(Direction.UP);
        assertThat(view.topics().getFirst().series()).extracting(TrendsView.SeriesPoint::resultId)
                .containsExactly(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L);
    }
}
