package interviewer.inw.learning;

/** The parts of an assessment graded after submitting. */
public enum AnswerType {
    /** The code review question: the candidate's review of the code (results since 2026-12-21). */
    CODE_REVIEW,
    /** The architecture design question (results since 2026-12-21). */
    DESIGN,
    /** Only in older results: the first LeetCode-style coding question. */
    CODING,
    /** Only in older results: the second coding question (2026-12-13 to 2026-12-21). */
    SECOND_CODING,
    /** Only in older results: the classic question, which is not graded (see {@code AssessmentResult#classicAnswer}). */
    CLASSIC
}
