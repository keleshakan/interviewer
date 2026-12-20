package interviewer.inw.llm;

/** Claude kept answering "too many requests" after the client's own retries. A later try may work. */
public class LlmRateLimitedException extends LlmException {
    public LlmRateLimitedException(String message) {
        super(message);
    }
}
