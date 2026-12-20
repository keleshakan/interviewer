package interviewer.inw.llm;

/** The Claude Code CLI has no valid sign-in; nothing will work until the user signs in. */
public class LlmNotSignedInException extends LlmException {
    public LlmNotSignedInException(String message) {
        super(message);
    }
}
