package interviewer.inw.grading;

/** A coding answer is still being graded, so its solution stays closed. */
public class SolutionsNotReadyException extends RuntimeException {

    public SolutionsNotReadyException() {
        super("The code is still being graded. The solutions open when grading is finished.");
    }
}
