package interviewer.inw.bank;

import interviewer.inw.learning.QuestionFingerprint;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** The review fingerprint is a copy of the bank hash; this keeps the two from drifting apart. */
class ContentHashParityTest {

    @Test
    void bothFormulasGiveTheSameHash() {
        String[][] samples = {
                {"A story.", "int x = 1;", "What is x?"},
                {null, null, "Only a question"},
                {"  Mixed\tCASE\nline ", "", "Why?"},
                {"Ünïcode scenario", "code();", "Question?"}};
        for (String[] s : samples) {
            assertThat(QuestionFingerprint.of(s[0], s[1], s[2])).isEqualTo(ContentHash.multipleChoice(s[0], s[1], s[2]));
        }
    }
}
