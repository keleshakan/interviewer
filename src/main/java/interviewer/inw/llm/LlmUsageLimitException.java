package interviewer.inw.llm;

/** The Claude subscription's usage limit is reached; waiting a few seconds will not help. */
public class LlmUsageLimitException extends LlmException {
    public LlmUsageLimitException(String message) {
        super(message);
    }
}
