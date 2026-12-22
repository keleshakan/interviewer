package interviewer.inw.learning;

import java.time.Instant;
import java.util.List;

/**
 * What the progress page shows, computed on the server from saved results (see {@link Trends}).
 *
 * @param assessments    the last 30 assessments, oldest first, so a chart can draw them left to right
 * @param averageSeconds mean time per section over those assessments; a section nobody recorded is null
 * @param topics         every topic with at least one attempt, weakest first
 */
public record TrendsView(List<AssessmentPoint> assessments, SectionSeconds averageSeconds, List<TopicTrend> topics) {

    /**
     * @param level        the level code (JUNIOR, MID, ...): points of different levels are not comparable
     * @param reviewPoints null while pending or failed, and for results from before the code review existed
     * @param designPoints null while pending or failed, and for results from before the design question existed
     * @param totalPoints  null until every graded answer is graded, and for a result without graded answers
     * @param seconds      time used per section; null where it was not recorded
     */
    public record AssessmentPoint(Long resultId, Instant completedAt, String level, int mcCorrect, int mcTotal,
                                  int mcPoints, Integer reviewPoints, Integer designPoints, Integer totalPoints,
                                  SectionSeconds seconds) {
    }

    /**
     * @param accuracy         percent of all attempts answered correctly
     * @param earlierAccuracy  percent over the attempts before the last five; null when {@code trend} is NONE
     * @param recentAccuracy   percent over the last five attempts; null when {@code trend} is NONE
     * @param series           running accuracy after each assessment that contained the topic, oldest first
     */
    public record TopicTrend(String topic, int attempts, int accuracy, Integer earlierAccuracy,
                             Integer recentAccuracy, Direction trend, List<SeriesPoint> series) {
    }

    public record SeriesPoint(Long resultId, int percent) {
    }

    /** NONE: fewer than 8 attempts, too noisy to call. FLAT: the change is under 15 points. */
    public enum Direction {
        UP, DOWN, FLAT, NONE
    }
}
