package interviewer.inw.assessment;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * The groups an assessment is written in: the three groups of multiple-choice questions, the code review question and
 * the design question. A group comes whole from the question bank or whole from the model, never half and half,
 * because the rules (different kinds, one "what is wrong" question) are per group.
 */
public enum AssessmentPart {
    STORY(3), CODE(2), CONCEPT(1), REVIEW(4), DESIGN(4);

    /** How much waiting a group saves when the bank supplies it: the review and design questions are the slowest. */
    private final int savedValue;

    AssessmentPart(int savedValue) {
        this.savedValue = savedValue;
    }

    public static Set<AssessmentPart> all() {
        return EnumSet.allOf(AssessmentPart.class);
    }

    /**
     * Every non-empty group set except the whole assessment, the biggest first and, among equally big ones, the one
     * that saves the most waiting first (review and design, story, code, concept).
     */
    public static List<Set<AssessmentPart>> partialSubsets() {
        List<Set<AssessmentPart>> subsets = new ArrayList<>();
        int groups = values().length;
        for (int mask = 1; mask < (1 << groups) - 1; mask++) {
            Set<AssessmentPart> subset = EnumSet.noneOf(AssessmentPart.class);
            for (AssessmentPart part : values()) {
                if ((mask & (1 << part.ordinal())) != 0) {
                    subset.add(part);
                }
            }
            subsets.add(subset);
        }
        subsets.sort(Comparator.<Set<AssessmentPart>>comparingInt(Set::size)
                .thenComparingInt(subset -> subset.stream().mapToInt(part -> part.savedValue).sum())
                .reversed());
        return subsets;
    }
}
