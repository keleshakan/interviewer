package interviewer.inw.learning;

import java.util.List;

/**
 * Everything the "Learn from Mistakes" page and the dashboard feedback show. Deliberately contains no question
 * texts or correct answers, so users cannot collect the question bank from it.
 */
public record LearningOverview(
        long assessmentCount,
        long questionCount,
        long correctCount,
        /** Overall advice; null when the user has no results yet. */
        String summary,
        /** Weakest topic first. */
        List<TopicSummary> topics
) {

    public enum TopicStatus {
        STRONG, PRACTICE, FOCUS
    }

    public record TopicSummary(String topic, long attempts, long correct, int percent, TopicStatus status,
                               String feedback) {
    }
}
