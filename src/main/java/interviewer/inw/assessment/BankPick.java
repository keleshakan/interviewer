package interviewer.inw.assessment;

import java.util.List;

/**
 * An assessment built from stored questions.
 *
 * @param refs the stored questions in it, for recording that the user was served them
 * @param seen how many of them this user was served before
 */
public record BankPick(GeneratedAssessment assessment, List<QuestionRef> refs, int seen) {
}
