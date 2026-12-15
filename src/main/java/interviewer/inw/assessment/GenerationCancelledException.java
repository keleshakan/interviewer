package interviewer.inw.assessment;

/**
 * The generation was cancelled (or its thread interrupted). Not an {@code LlmException} on purpose: the catches that
 * keep a generation going after a failed review or rewrite must let it through.
 */
public class GenerationCancelledException extends RuntimeException {

    public GenerationCancelledException() {
        super("Preparing the assessment was cancelled.");
    }

    /** Throws when the current thread was interrupted, so a cancel that surfaced as another failure is not lost. */
    static void throwIfInterrupted() {
        if (Thread.currentThread().isInterrupted()) {
            throw new GenerationCancelledException();
        }
    }
}
