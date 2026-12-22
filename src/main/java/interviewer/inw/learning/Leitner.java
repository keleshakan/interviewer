package interviewer.inw.learning;

import java.time.Duration;
import java.time.Instant;

/**
 * The review schedule: five boxes with growing gaps. A correct answer moves a question one box up, a wrong or missed
 * one sends it back to box 1. Nothing is ever removed, so a question learned long ago can still come back.
 */
public final class Leitner {

    static final int MIN_BOX = 1;
    static final int MAX_BOX = 5;
    private static final int[] DAYS = {1, 3, 7, 14, 30};

    /** Where a question goes next: its box and when it is due again. */
    public record Step(int box, Instant dueAt) {
    }

    private Leitner() {
    }

    /** Days until the next review of a question in this box; a box outside 1..5 is treated as the nearest one. */
    public static int intervalDays(int box) {
        return DAYS[Math.max(MIN_BOX, Math.min(MAX_BOX, box)) - 1];
    }

    public static Step afterCorrect(int box, Instant now) {
        int next = Math.min(MAX_BOX, Math.max(MIN_BOX, box) + 1);
        return new Step(next, now.plus(Duration.ofDays(intervalDays(next))));
    }

    public static Step afterWrong(Instant now) {
        return new Step(MIN_BOX, now.plus(Duration.ofDays(intervalDays(MIN_BOX))));
    }
}
