package interviewer.inw.learning;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class LeitnerTest {

    private static final Instant NOW = Instant.parse("2026-12-22T10:00:00Z");

    @Test
    void theGapsAre1_3_7_14_30DaysForBoxes1To5() {
        assertThat(new int[]{Leitner.intervalDays(1), Leitner.intervalDays(2), Leitner.intervalDays(3),
                Leitner.intervalDays(4), Leitner.intervalDays(5)}).containsExactly(1, 3, 7, 14, 30);
    }

    @Test
    void aCorrectAnswerMovesOneBoxUpAndDueAfterTheGapOfTheNewBox() {
        Leitner.Step step = Leitner.afterCorrect(1, NOW);

        assertThat(step.box()).isEqualTo(2);
        assertThat(step.dueAt()).isEqualTo(Instant.parse("2026-12-25T10:00:00Z"));
        assertThat(Leitner.afterCorrect(2, NOW).dueAt()).isEqualTo(Instant.parse("2026-12-29T10:00:00Z"));
        assertThat(Leitner.afterCorrect(3, NOW).dueAt()).isEqualTo(Instant.parse("2027-01-05T10:00:00Z"));
        assertThat(Leitner.afterCorrect(4, NOW)).isEqualTo(new Leitner.Step(5, Instant.parse("2027-01-21T10:00:00Z")));
    }

    @Test
    void boxFiveStaysInBoxFiveAndIsNeverRemoved() {
        Leitner.Step step = Leitner.afterCorrect(5, NOW);

        assertThat(step.box()).isEqualTo(5);
        assertThat(step.dueAt()).isEqualTo(Instant.parse("2027-01-21T10:00:00Z"));
    }

    @Test
    void aWrongAnswerGoesBackToBoxOneDueTomorrow() {
        assertThat(Leitner.afterWrong(NOW)).isEqualTo(new Leitner.Step(1, Instant.parse("2026-12-23T10:00:00Z")));
    }

    @Test
    void aBoxOutsideTheRangeIsClamped() {
        assertThat(Leitner.afterCorrect(0, NOW).box()).isEqualTo(2);
        assertThat(Leitner.afterCorrect(9, NOW).box()).isEqualTo(5);
        assertThat(Leitner.intervalDays(-3)).isEqualTo(1);
    }
}
