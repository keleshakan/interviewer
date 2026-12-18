package interviewer.inw.llm;

/** The model hit the output token limit before it finished its answer, so the answer is unusable. */
public class LlmCutOffException extends LlmException {
    public LlmCutOffException(String message) {
        super(message);
    }
}
