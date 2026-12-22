package interviewer.inw.learning;

import java.time.Instant;
import java.util.List;

/**
 * A past assessment with its multiple-choice questions, answer key included. Only built for a saved (so submitted)
 * result of the signed-in owner. The code review and design details come from the grading endpoints, not from here.
 *
 * @see ResultSummary for the fields
 */
public record ResultDetail(Long id, String level, String levelLabel, Instant completedAt, int correctCount,
                           int totalCount, int multipleChoicePoints, int multipleChoiceMaxPoints,
                           List<ResultSummary.PartSummary> parts, Integer totalPoints, int maxPoints,
                           SectionSeconds timeUsed, List<QuestionDetail> questions) {

    /**
     * @param options all four options in the order shown; null for results saved before options were kept
     */
    public record QuestionDetail(int number, String topic, String scenario, String code, String question,
                                 List<String> options, String yourAnswer, String correctAnswer, boolean correct,
                                 String explanation) {
    }

    static ResultDetail of(AssessmentResult result, List<QuestionDetail> questions) {
        ResultSummary s = ResultSummary.of(result);
        return new ResultDetail(s.id(), s.level(), s.levelLabel(), s.completedAt(), s.correctCount(), s.totalCount(),
                s.multipleChoicePoints(), s.multipleChoiceMaxPoints(), s.parts(), s.totalPoints(), s.maxPoints(),
                s.timeUsed(), questions);
    }
}
