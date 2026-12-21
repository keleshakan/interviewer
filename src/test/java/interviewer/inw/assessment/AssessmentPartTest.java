package interviewer.inw.assessment;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class AssessmentPartTest {

    @Test
    void partialSubsetsAreEveryProperNonEmptySetBiggestFirst() {
        List<Set<AssessmentPart>> subsets = AssessmentPart.partialSubsets();

        assertThat(subsets).hasSize(30).doesNotHaveDuplicates();
        assertThat(subsets).noneMatch(Set::isEmpty).noneMatch(set -> set.size() == 5);
        assertThat(subsets).extracting(Set::size).isSortedAccordingTo(java.util.Comparator.reverseOrder());
    }

    @Test
    void amongEquallyBigSetsTheOneSavingTheMostWaitingComesFirst() {
        List<Set<AssessmentPart>> subsets = AssessmentPart.partialSubsets();

        assertThat(subsets.get(0)).containsExactlyInAnyOrder(AssessmentPart.STORY, AssessmentPart.CODE,
                AssessmentPart.REVIEW, AssessmentPart.DESIGN);
        // Single groups at the end: review, design, story, code, concept.
        assertThat(subsets.subList(25, 30)).containsExactly(Set.of(AssessmentPart.REVIEW),
                Set.of(AssessmentPart.DESIGN), Set.of(AssessmentPart.STORY), Set.of(AssessmentPart.CODE),
                Set.of(AssessmentPart.CONCEPT));
    }
}
