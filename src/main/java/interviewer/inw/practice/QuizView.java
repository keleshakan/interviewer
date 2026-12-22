package interviewer.inw.practice;

import java.time.Instant;
import java.util.List;

/**
 * What the browser gets when a practice session starts: the questions and their shuffled options, never the correct
 * option, the explanation or a bank id. Shared with the review session of a later step, so the names are neutral.
 */
public record QuizView(String sessionId, String source, String level, int requested, int served, boolean shortfall,
                       String message, List<QuizQuestionView> questions) {

    public record QuizQuestionView(int number, String topic, String scenario, String code, String question,
                                   List<String> options) {
    }

    /** A review answer: the same fields plus where the question went in the schedule (null if its item is gone). */
    public record ReviewAnswerResult(int number, boolean correct, int correctOptionIndex, String explanation,
                                     int answeredCount, int totalCount, Integer box, Instant nextDueAt) {
    }

    /** The reply to one answer: the key of that question only. */
    public record QuizAnswerResult(int number, boolean correct, int correctOptionIndex, String explanation,
                                   int answeredCount, int totalCount) {
    }
}
