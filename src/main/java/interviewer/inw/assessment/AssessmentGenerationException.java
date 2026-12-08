package interviewer.inw.assessment;

import interviewer.inw.llm.LlmException;

/** The model answered, but the assessment it produced is unusable. */
public class AssessmentGenerationException extends LlmException {
    public AssessmentGenerationException(String message) {
        super(message);
    }
}
