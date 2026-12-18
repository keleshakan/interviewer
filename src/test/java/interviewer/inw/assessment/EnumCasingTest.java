package interviewer.inw.assessment;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Claude does not guarantee the letter case of enum values, so the code reading them ignores it. */
class EnumCasingTest {

    @Test
    void topicsAreMatchedIgnoringCase() {
        assertThat(AssessmentSchema.canonicalTopic("concurrency")).isEqualTo("Concurrency");
        assertThat(AssessmentSchema.canonicalTopic(" JVM & PERFORMANCE ")).isEqualTo("JVM & Performance");
        assertThat(AssessmentSchema.canonicalTopic("Something else")).isEqualTo("Something else");
        assertThat(AssessmentSchema.canonicalTopic(null)).isNull();
    }

    @Test
    void kindsAreMatchedIgnoringCase() {
        String name = QuestionKinds.CONCEPT.get(0).name();

        assertThat(QuestionKinds.byName(name.toUpperCase())).isSameAs(QuestionKinds.CONCEPT.get(0));
        assertThat(QuestionKinds.byName(name.toLowerCase())).isSameAs(QuestionKinds.CONCEPT.get(0));
    }
}
