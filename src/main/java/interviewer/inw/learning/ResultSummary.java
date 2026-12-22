package interviewer.inw.learning;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * One past assessment in the results history: points per part, without any question text. Everything is computed
 * here on the server, so the browser only shows it.
 *
 * @param totalPoints null until every graded answer is graded (see {@link AssessmentPoints#total})
 * @param maxPoints   the highest total for the weights this result was taken with (100 now, 100 in the oldest layout too)
 */
public record ResultSummary(Long id, String level, String levelLabel, Instant completedAt, int correctCount,
                            int totalCount, int multipleChoicePoints, int multipleChoiceMaxPoints,
                            List<PartSummary> parts, Integer totalPoints, int maxPoints, SectionSeconds timeUsed) {

    /**
     * @param key    "review", "design", or "coding" and "coding2" in older results
     * @param status PENDING while graded, DONE, or FAILED (also when an expected answer row is missing)
     * @param points null until graded
     */
    public record PartSummary(String key, GradingStatus status, Integer points, int maxPoints) {
    }

    /** Needs the evaluations loaded (or an open session) for the points. */
    static ResultSummary of(AssessmentResult result) {
        int perQuestion = AssessmentPoints.perQuestion(result);
        int mcMax = result.getTotalCount() * perQuestion;
        Map<AnswerType, AnswerEvaluation> byType = result.getEvaluations().stream()
                .collect(Collectors.toMap(AnswerEvaluation::getType, Function.identity(), (a, b) -> a));
        List<PartSummary> parts = new ArrayList<>();
        // No graded rows (or only the unscored classic one): no parts, and the points are multiple choice only.
        if (AssessmentPoints.hasGradedAnswers(result)) {
            int answerMax = AssessmentPoints.answerMax(result);
            for (AnswerType type : AssessmentPoints.gradedTypes(result)) {
                AnswerEvaluation evaluation = byType.get(type);
                GradingStatus status = evaluation == null ? GradingStatus.FAILED : evaluation.getStatus();
                parts.add(new PartSummary(key(type), status, AssessmentPoints.answer(result, evaluation), answerMax));
            }
        }
        int maxPoints = mcMax + parts.size() * AssessmentPoints.answerMax(result);
        return new ResultSummary(result.getId(), result.getSeniority().name(), result.getSeniority().label(),
                result.getCompletedAt(), result.getCorrectCount(), result.getTotalCount(),
                result.getCorrectCount() * perQuestion, mcMax, parts, AssessmentPoints.total(result), maxPoints,
                result.getTimeUsed());
    }

    // The same keys as grading.EvaluationView; copied because grading depends on learning, not the other way round.
    private static String key(AnswerType type) {
        return switch (type) {
            case CODE_REVIEW -> "review";
            case DESIGN -> "design";
            case CODING -> "coding";
            case SECOND_CODING -> "coding2";
            case CLASSIC -> "classic";
        };
    }
}
