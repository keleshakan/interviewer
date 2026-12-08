package interviewer.inw.llm;

/** The LLM server could not be reached or did not return a usable answer. The message is safe to show to users. */
public class LlmException extends RuntimeException {
    public LlmException(String message) {
        super(message);
    }
}
