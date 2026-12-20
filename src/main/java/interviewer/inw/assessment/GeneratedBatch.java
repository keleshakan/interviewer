package interviewer.inw.assessment;

import java.util.List;

/**
 * One group of questions written for the question bank, with only the questions that passed every check (see
 * {@link AssessmentGenerator#generateBatch}). The bank package depends on this, never the other way round.
 *
 * @param written      how many questions the model wrote; {@code written - mc.size() - coding.size()} were dropped
 * @param reviewFailed the blind review did not complete, so nothing was kept: unreviewed is not checked
 */
public record GeneratedBatch(Seniority level, Kind kind, int written, List<CheckedQuestion> mc,
                             List<CheckedCoding> coding, boolean reviewFailed) {

    /** What one batch writes: 3 story, 3 code or 4 concept questions, or 2 coding questions. */
    public enum Kind { STORY, CODE, CONCEPT, CODING }

    /**
     * A multiple-choice question that passed the rules, the snippet run and the review. The options are not shuffled:
     * the consumer decides their order.
     *
     * @param group         "story", "code" or "concept"
     * @param kind          the kind of question the plan asked for (see {@link QuestionKinds})
     * @param verifiedByRun running the snippet confirmed the correct answer
     */
    public record CheckedQuestion(String group, String kind, boolean asksWhatIsWrong, String topic, String scenario,
                                  String code, String question, String correctAnswer, List<String> wrongAnswers,
                                  String explanation, boolean verifiedByRun) {
    }

    /** A coding question with working hidden tests; {@code pattern} is the short name (see {@link CodingPatterns}). */
    public record CheckedCoding(String pattern, GeneratedAssessment.CodingQuestion question) {
    }
}
