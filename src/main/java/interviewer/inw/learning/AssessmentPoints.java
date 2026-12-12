package interviewer.inw.learning;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The points of an assessment, out of 100: 4 per correct multiple-choice question (10 questions, 40 points) and up
 * to 30 for each of the two coding answers, which is its 0-100 grading score times 0.3. Computed only on the server,
 * so the browser just shows them.
 *
 * <p>Results from before 2026-12-13 have one coding answer and keep the weights they were taken with: 5 points per
 * multiple-choice question and up to 50 for the coding answer.
 */
public final class AssessmentPoints {

    public static final int PER_MULTIPLE_CHOICE_QUESTION = 4;
    /** The highest points of each coding answer. */
    public static final int CODING_MAX = 30;
    /** The coding answers in order: the first and the second coding question. */
    public static final List<AnswerType> CODING_TYPES = List.of(AnswerType.CODING, AnswerType.SECOND_CODING);

    private static final int OLD_PER_MULTIPLE_CHOICE_QUESTION = 5;
    private static final int OLD_CODING_MAX = 50;

    private AssessmentPoints() {
    }

    /** The evaluation type of coding question {@code index} (0-based). */
    public static AnswerType codingType(int index) {
        return CODING_TYPES.get(index);
    }

    public static int multipleChoice(int correctCount) {
        return correctCount * PER_MULTIPLE_CHOICE_QUESTION;
    }

    public static int multipleChoiceMax(int questionCount) {
        return multipleChoice(questionCount);
    }

    /** The points for a coding grading score of 0-100. */
    public static int coding(int score) {
        return scaled(score, CODING_MAX);
    }

    /** The highest total for an assessment with {@code questionCount} multiple-choice questions (100 for 10). */
    public static int max(int questionCount) {
        return multipleChoiceMax(questionCount) + CODING_TYPES.size() * CODING_MAX;
    }

    /** The highest points of one coding answer of {@code result}: 30, or 50 in an older result. */
    public static int codingMax(AssessmentResult result) {
        return isOld(result) ? OLD_CODING_MAX : CODING_MAX;
    }

    /** The points of a graded coding answer of {@code result}, or null until it is graded. */
    public static Integer coding(AssessmentResult result, AnswerEvaluation evaluation) {
        if (evaluation == null || evaluation.getStatus() != GradingStatus.DONE || evaluation.getScore() == null) {
            return null;
        }
        return scaled(evaluation.getScore(), codingMax(result));
    }

    /**
     * The total of a saved result, or null until every coding answer is graded. A coding answer that could not be
     * graded (FAILED) gives no total either: a failure of the grader should not cost the candidate its points.
     */
    public static Integer total(AssessmentResult result) {
        Map<AnswerType, AnswerEvaluation> byType = result.getEvaluations().stream()
                .collect(Collectors.toMap(AnswerEvaluation::getType, Function.identity(), (a, b) -> a));
        List<AnswerType> types = isOld(result) ? List.of(AnswerType.CODING) : CODING_TYPES;
        int total = result.getCorrectCount()
                * (isOld(result) ? OLD_PER_MULTIPLE_CHOICE_QUESTION : PER_MULTIPLE_CHOICE_QUESTION);
        for (AnswerType type : types) {
            Integer points = coding(result, byType.get(type));
            if (points == null) {
                return null;
            }
            total += points;
        }
        return total;
    }

    /** A result with a single coding answer, from before the second coding question existed. */
    private static boolean isOld(AssessmentResult result) {
        return result.getEvaluations().stream().noneMatch(e -> e.getType() == AnswerType.SECOND_CODING);
    }

    private static int scaled(int score, int max) {
        return (int) Math.round(Math.max(0, Math.min(100, score)) * max / 100.0);
    }
}
