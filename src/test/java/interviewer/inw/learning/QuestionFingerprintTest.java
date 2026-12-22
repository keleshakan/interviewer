package interviewer.inw.learning;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class QuestionFingerprintTest {

    @Test
    void caseAndWhitespaceDoNotMatter() {
        assertThat(QuestionFingerprint.of("A story.", "int x = 1;", "What is x?"))
                .isEqualTo(QuestionFingerprint.of("a  STORY.\n", " int x =  1;", "what is x?"))
                .hasSize(64).matches("[0-9a-f]+");
    }

    @Test
    void nullAndEmptyAreTheSameAndAnotherFieldIsAnotherQuestion() {
        assertThat(QuestionFingerprint.of(null, "", "q")).isEqualTo(QuestionFingerprint.of("", null, "q"));
        assertThat(QuestionFingerprint.of("story", "code", "q")).isNotEqualTo(QuestionFingerprint.of("code", "story", "q"));
        assertThat(QuestionFingerprint.of("s", "c", "q1")).isNotEqualTo(QuestionFingerprint.of("s", "c", "q2"));
    }
}
