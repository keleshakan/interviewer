package interviewer.inw.assessment;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class AssessmentPartTest {

    @Test
    void partialSubsetsAreEveryProperNonEmptySetBiggestFirst() {
        List<Set<AssessmentPart>> subsets = AssessmentPart.partialSubsets();

        assertThat(subsets).hasSize(14).doesNotHaveDuplicates();
        assertThat(subsets).noneMatch(Set::isEmpty).noneMatch(set -> set.size() == 4);
        assertThat(subsets).extracting(Set::size).isSortedAccordingTo(java.util.Comparator.reverseOrder());
    }

    @Test
    void amongEquallyBigSetsTheOneSavingTheMostWaitingComesFirst() {
        List<Set<AssessmentPart>> subsets = AssessmentPart.partialSubsets();

        assertThat(subsets.get(0)).containsExactlyInAnyOrder(AssessmentPart.CODING, AssessmentPart.STORY,
                AssessmentPart.CODE);
        assertThat(subsets.get(3)).containsExactlyInAnyOrder(AssessmentPart.STORY, AssessmentPart.CODE,
                AssessmentPart.CONCEPT);
        // Single groups at the end: coding, story, code, concept.
        assertThat(subsets.subList(10, 14)).containsExactly(Set.of(AssessmentPart.CODING),
                Set.of(AssessmentPart.STORY), Set.of(AssessmentPart.CODE), Set.of(AssessmentPart.CONCEPT));
    }
}
