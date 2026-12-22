package interviewer.inw.bank;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

class PracticeSelectionTest {

    private static McRef ref(long id, String topic) {
        return new McRef(id, "concept", "kind", false, topic, 0);
    }

    private static final List<McRef> POOL = List.of(ref(1, "A"), ref(2, "A"), ref(3, "A"), ref(4, "B"), ref(5, "B"),
            ref(6, "C"));

    private static String topicOf(long id) {
        return POOL.stream().filter(r -> r.id() == id).findFirst().orElseThrow().topic();
    }

    @Test
    void unseenQuestionsComeBeforeSeenOnesAndLeastServedFirst() {
        List<McRef> pool = List.of(ref(1, "A"), ref(2, "A"), ref(3, "A"), ref(4, "A"));

        List<Long> chosen = PracticeSelection.select(pool, Map.of(1L, 5, 2L, 1, 3L, 2), 4, new Random(1));

        assertThat(chosen).containsExactly(4L, 2L, 3L, 1L);
    }

    @Test
    void topicsTakeTurns() {
        List<Long> chosen = PracticeSelection.select(POOL, Map.of(), 3, new Random(7));

        assertThat(chosen.stream().map(PracticeSelectionTest::topicOf)).containsExactlyInAnyOrder("A", "B", "C");
    }

    @Test
    void aSmallTopicRunsOutAndTheOthersContinue() {
        List<Long> chosen = PracticeSelection.select(POOL, Map.of(), 6, new Random(3));

        assertThat(chosen).containsExactlyInAnyOrder(1L, 2L, 3L, 4L, 5L, 6L);
        // The first round has one question of each topic.
        assertThat(chosen.subList(0, 3).stream().map(PracticeSelectionTest::topicOf).distinct()).hasSize(3);
    }

    @Test
    void theCountIsACapAndFewerQuestionsAreReturnedWhenTheBankHasFewer() {
        assertThat(PracticeSelection.select(POOL, Map.of(), 2, new Random(1))).hasSize(2);
        assertThat(PracticeSelection.select(POOL, Map.of(), 20, new Random(1))).hasSize(6);
    }

    @Test
    void anEmptyPoolGivesNothing() {
        assertThat(PracticeSelection.select(List.of(), Map.of(), 5, new Random(1))).isEmpty();
    }

    @Test
    void theSameSeedGivesTheSameQuestions() {
        List<Long> first = PracticeSelection.select(POOL, Map.of(), 4, new Random(42));
        List<Long> second = PracticeSelection.select(POOL, Map.of(), 4, new Random(42));

        assertThat(first).isEqualTo(second);
    }

    @Test
    void noQuestionIsChosenTwice() {
        List<McRef> big = new ArrayList<>();
        for (long i = 0; i < 40; i++) {
            big.add(ref(i, "T" + (i % 5)));
        }

        assertThat(PracticeSelection.select(big, Map.of(), 20, new Random(9))).doesNotHaveDuplicates().hasSize(20);
    }
}
