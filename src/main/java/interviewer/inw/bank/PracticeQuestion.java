package interviewer.inw.bank;

import java.util.List;

/**
 * A stored question ready for practice. Server side only: it holds the correct option and the explanation, which the
 * browser may see only after it answered this very question.
 */
public record PracticeQuestion(long bankId, String topic, String scenario, String code, String question,
                               List<String> options, int correctIndex, String explanation) {
}
