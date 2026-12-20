package interviewer.inw.bank;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ContentHashTest {

    @Test
    void normalizingIgnoresCaseAndSpacing() {
        assertThat(ContentHash.normalize("  Hello \n\t World  ")).isEqualTo("hello world");
        assertThat(ContentHash.normalize(null)).isEmpty();
    }

    @Test
    void sameTextWithDifferentSpacingHasTheSameHash() {
        String a = ContentHash.multipleChoice("A story.", "int x = 1;", "What is x?");
        String b = ContentHash.multipleChoice("a  STORY.\n", " int x =  1;", "what is x?");

        assertThat(a).isEqualTo(b).hasSize(64).matches("[0-9a-f]+");
    }

    @Test
    void differentTextOrADifferentFieldChangesTheHash() {
        String base = ContentHash.multipleChoice("story", "code", "question");

        assertThat(ContentHash.multipleChoice("story", "code", "other")).isNotEqualTo(base);
        // The same words in another field are another question.
        assertThat(ContentHash.multipleChoice("code", "story", "question")).isNotEqualTo(base);
        assertThat(ContentHash.multipleChoice(null, "code", "question")).isNotEqualTo(base);
    }

    @Test
    void codingHashUsesTitleAndDescription() {
        assertThat(ContentHash.coding("Two Sum", "Find  two numbers"))
                .isEqualTo(ContentHash.coding("two sum", "find two numbers"))
                .isNotEqualTo(ContentHash.coding("Two Sum", "Find three numbers"));
    }
}
