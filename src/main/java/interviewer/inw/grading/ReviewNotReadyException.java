package interviewer.inw.grading;

/** The answer is still being graded, so its details (which include the answer key) are not shown yet. */
public class ReviewNotReadyException extends RuntimeException {

    public ReviewNotReadyException() {
        super("This answer is still being graded. The details open when grading is finished.");
    }
}
