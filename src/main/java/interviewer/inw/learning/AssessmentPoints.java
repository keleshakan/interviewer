package interviewer.inw.learning;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The points of an assessment, out of 100: 4 per correct multiple-choice question (10 questions, 40 points) and up
 * to 30 each for the code review and the design answer, which is its 0-100 grading score times 0.3. Computed only on
 * the server, so the browser just shows them.
 *
 * <p>Older results keep the weights they were taken with. From 2026-12-13 to 2026-12-21 the graded answers were two
 * coding answers of up to 30 each (with 4 per multiple-choice question); before that one coding answer of up to 50,
 * with 5 per multiple-choice question.
 */
public final class AssessmentPoints {

    public static final int PER_MULTIPLE_CHOICE_QUESTION = 4;
    /** The highest points of each graded answer (code review, design). */
    public static final int ANSWER_MAX = 30;
    /** The graded answers in order: the code review, then the design question. */
    public static final List<AnswerType> GRADED_TYPES = List.of(AnswerType.CODE_REVIEW, AnswerType.DESIGN);

    private static final List<AnswerType> TWO_CODING_TYPES = List.of(AnswerType.CODING, AnswerType.SECOND_CODING);
    private static final int OLDEST_PER_MULTIPLE_CHOICE_QUESTION = 5;
    private static final int OLDEST_CODING_MAX = 50;

    private AssessmentPoints() {
    }

    public static int multipleChoice(int correctCount) {
        return correctCount * PER_MULTIPLE_CHOICE_QUESTION;
    }

    public static int multipleChoiceMax(int questionCount) {
        return multipleChoice(questionCount);
    }

    /** The points for a grading score of 0-100. */
    public static int answer(int score) {
        return scaled(score, ANSWER_MAX);
    }

    /** The highest total for an assessment with {@code questionCount} multiple-choice questions (100 for 10). */
    public static int max(int questionCount) {
        return multipleChoiceMax(questionCount) + GRADED_TYPES.size() * ANSWER_MAX;
    }

    /** The graded answer types of {@code result}, in order, by the generation of assessment it comes from. */
    public static List<AnswerType> gradedTypes(AssessmentResult result) {
        if (has(result, AnswerType.CODE_REVIEW) || has(result, AnswerType.DESIGN)) {
            return GRADED_TYPES;
        }
        return has(result, AnswerType.SECOND_CODING) ? TWO_CODING_TYPES : List.of(AnswerType.CODING);
    }

    /** The highest points of one graded answer of {@code result}: 30, or 50 in the oldest results. */
    public static int answerMax(AssessmentResult result) {
        return isOldest(result) ? OLDEST_CODING_MAX : ANSWER_MAX;
    }

    /**
     * True when {@code result} has at least one graded answer row. One without (nothing saved, or only the unscored
     * classic answer) was never a coding result, so it must not get the coding weights or a phantom graded part.
     */
    public static boolean hasGradedAnswers(AssessmentResult result) {
        return result.getEvaluations().stream().anyMatch(e -> e.getType() != AnswerType.CLASSIC);
    }

    /** The points of one correct multiple-choice question of {@code result}: 5 in the oldest layout, 4 otherwise. */
    public static int perQuestion(AssessmentResult result) {
        return hasGradedAnswers(result) && isOldest(result)
                ? OLDEST_PER_MULTIPLE_CHOICE_QUESTION : PER_MULTIPLE_CHOICE_QUESTION;
    }

    /** The points of a graded answer of {@code result}, or null until it is graded. */
    public static Integer answer(AssessmentResult result, AnswerEvaluation evaluation) {
        if (evaluation == null || evaluation.getStatus() != GradingStatus.DONE || evaluation.getScore() == null) {
            return null;
        }
        return scaled(evaluation.getScore(), answerMax(result));
    }

    /**
     * The total of a saved result, or null until every graded answer is graded. An answer that could not be graded
     * (FAILED) gives no total either: a failure of the grader should not cost the candidate its points.
     */
    public static Integer total(AssessmentResult result) {
        Map<AnswerType, AnswerEvaluation> byType = result.getEvaluations().stream()
                .collect(Collectors.toMap(AnswerEvaluation::getType, Function.identity(), (a, b) -> a));
        int total = result.getCorrectCount()
                * (isOldest(result) ? OLDEST_PER_MULTIPLE_CHOICE_QUESTION : PER_MULTIPLE_CHOICE_QUESTION);
        for (AnswerType type : gradedTypes(result)) {
            Integer points = answer(result, byType.get(type));
            if (points == null) {
                return null;
            }
            total += points;
        }
        return total;
    }

    /** A result with a single coding answer, from before the second coding question existed. */
    private static boolean isOldest(AssessmentResult result) {
        return gradedTypes(result).equals(List.of(AnswerType.CODING));
    }

    private static boolean has(AssessmentResult result, AnswerType type) {
        return result.getEvaluations().stream().anyMatch(e -> e.getType() == type);
    }

    private static int scaled(int score, int max) {
        return (int) Math.round(Math.max(0, Math.min(100, score)) * max / 100.0);
    }
}
