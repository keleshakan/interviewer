package interviewer.inw.learning;

/** The parts of an assessment graded after submitting. */
public enum AnswerType {
    /** The first coding question. */
    CODING,
    /** The second coding question (results since 2026-12-13). */
    SECOND_CODING,
    /** Only in older results: the classic question is no longer graded (see {@code AssessmentResult#classicAnswer}). */
    CLASSIC
}
