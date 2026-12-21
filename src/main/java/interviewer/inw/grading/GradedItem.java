package interviewer.inw.grading;

/**
 * What the grading found for one planted issue of the code review or one rubric point of the design question. Stored
 * as JSON in {@code AnswerEvaluation.detailsJson} and shown on the result page after grading.
 *
 * @param label    for an issue its category and location, such as "SECURITY · findByName"; null for a rubric point
 * @param text     the issue or the rubric point
 * @param expected for an issue the expected fix; null for a rubric point
 * @param weight   1 for an issue; 1-3 for a rubric point
 * @param note     the grader's one-sentence reason
 */
public record GradedItem(String label, String text, String expected, int weight, Verdict verdict, String note) {

    /** Whether the answer covers the point. */
    public enum Verdict { COVERED, PARTIAL, MISSED }
}
