package interviewer.inw.assessment;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Some whole groups built from stored questions, already in candidate form (options shuffled). A group that is not in
 * {@code parts} is empty (or null for the code review and design question) here and has to be written live.
 *
 * @param refs the stored questions in it, for recording that the user was served them
 * @param seen how many of them this user was served before
 */
public record BankGroups(
        Set<AssessmentPart> parts,
        List<GeneratedAssessment.MultipleChoiceQuestion> stories,
        List<GeneratedAssessment.MultipleChoiceQuestion> code,
        List<GeneratedAssessment.MultipleChoiceQuestion> concepts,
        GeneratedAssessment.CodeReviewQuestion codeReview,
        GeneratedAssessment.DesignQuestion design,
        List<QuestionRef> refs,
        int seen) {

    /** The topics the stored multiple-choice questions use; the live groups must avoid them. */
    public Set<String> topics() {
        Set<String> topics = new HashSet<>();
        for (List<GeneratedAssessment.MultipleChoiceQuestion> group : List.of(stories, code, concepts)) {
            group.forEach(q -> topics.add(q.topic()));
        }
        return topics;
    }
}
