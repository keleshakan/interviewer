package interviewer.inw.bank;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class NearDuplicatesTest {

    private static final String ORIGINAL = "Which collection keeps insertion order and rejects duplicate elements "
            + "when you add the same value twice in a loop";

    @Test
    void identicalTextIsSimilar() {
        assertThat(NearDuplicates.similar(ORIGINAL, ORIGINAL)).isTrue();
    }

    @Test
    void aLightRewordingIsSimilar() {
        // 16 shared words of 19 different ones: about 0.84.
        String reworded = "Which collection keeps insertion order and rejects duplicate elements "
                + "when you add the same value twice in a cycle repeatedly";

        assertThat(NearDuplicates.similar(ORIGINAL, reworded)).isTrue();
    }

    @Test
    void differentQuestionsAreNotSimilar() {
        assertThat(NearDuplicates.similar(ORIGINAL,
                "What does the volatile keyword guarantee about visibility between threads")).isFalse();
    }

    @Test
    void shortWordsAndCaseDoNotCount() {
        assertThat(NearDuplicates.words("A to Be IT")).isEmpty();
        assertThat(NearDuplicates.words("Stack STACK stack")).containsExactly("stack");
    }

    @Test
    void emptyTextIsNeverSimilar() {
        assertThat(NearDuplicates.similar("", "")).isFalse();
        assertThat(NearDuplicates.similar(null, ORIGINAL)).isFalse();
    }
}
