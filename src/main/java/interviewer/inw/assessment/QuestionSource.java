package interviewer.inw.assessment;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiPredicate;

/**
 * Where ready-made questions come from. The question bank implements it, so the assessment package never depends on
 * the bank package.
 */
public interface QuestionSource {

    /** Supplies nothing: every assessment is generated live. */
    QuestionSource NONE = new QuestionSource() {
        @Override
        public Optional<BankPick> pickFull(Seniority level, String username) {
            return Optional.empty();
        }

        @Override
        public void markServed(String username, List<QuestionRef> refs) {
        }
    };

    /**
     * A whole assessment (every multiple-choice group, the code review and the design question) built from stored
     * questions, or empty when that is not possible (today always: the code review and design questions are not
     * stored yet); the caller then generates live. Quick (database reads only), never calls the model and never
     * throws.
     */
    Optional<BankPick> pickFull(Seniority level, String username);

    /**
     * As many whole groups as the bank can supply when it cannot supply everything: the biggest set of groups first,
     * and among equally big ones the one that saves the most waiting (see {@link AssessmentPart#partialSubsets}).
     * Never the whole assessment (that is {@link #pickFull}); empty when no group can come from the bank.
     *
     * @param plannable asked for each candidate set with the topics its questions use: whether the groups left over
     *                  can still be planned around those topics (see {@link QuestionPlan#canPlan})
     */
    default Optional<BankGroups> pickGroups(Seniority level, String username,
                                            BiPredicate<Set<AssessmentPart>, Set<String>> plannable) {
        return Optional.empty();
    }

    /** Records that the user was shown these questions. Never throws. */
    void markServed(String username, List<QuestionRef> refs);
}
