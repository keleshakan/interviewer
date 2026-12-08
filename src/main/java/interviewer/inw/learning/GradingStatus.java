package interviewer.inw.learning;

public enum GradingStatus {
    /** Waiting for or being graded in the background. */
    PENDING,
    DONE,
    /** Grading failed or was interrupted (for example by a restart); the answer is kept but has no score. */
    FAILED
}
