package interviewer.inw.grading;

import interviewer.inw.learning.AnswerType;
import interviewer.inw.learning.GradingStatus;

import java.util.List;
import java.util.Map;

/**
 * What the candidate sees of the grading of the code review and design answers.
 *
 * @param parts       one per graded answer, in order: the code review, then the design question (older results have
 *                    their coding answers here, without a question or items)
 * @param totalPoints the assessment's points out of 100; null until every answer is graded, and when one could not be
 *                    graded (see {@code AssessmentPoints#total})
 */
public record EvaluationView(List<Part> parts, Integer totalPoints) {

    /**
     * @param key       "review", "design", or "coding" and "coding2" in older results
     * @param score     the grading score, 0-100
     * @param points    the points of this answer; null until graded
     * @param maxPoints the highest points of this answer (30; 50 in the oldest results)
     * @param question  the question as it was asked, including the planted issues or the rubric; null while the
     *                  answer is PENDING, so nothing hidden is shown before the grading is done
     * @param items     what the grading found for each planted issue or rubric point; empty until graded
     */
    public record Part(String key, GradingStatus status, Integer score, Integer points, int maxPoints,
                       String feedback, Map<String, Object> question, List<GradedItem> items) {
    }

    /** The key the result page uses for an answer type. */
    static String key(AnswerType type) {
        return switch (type) {
            case CODE_REVIEW -> "review";
            case DESIGN -> "design";
            case CODING -> "coding";
            case SECOND_CODING -> "coding2";
            case CLASSIC -> "classic";
        };
    }
}
