package interviewer.inw.practice;

import java.io.Serializable;
import java.time.Instant;
import java.util.List;

/**
 * A practice session kept in the HTTP session, so the answers stay on the server until a question is answered. It
 * belongs to one user and is replaced by the next session that user starts. The check-and-mark of an answer is
 * synchronized, so two parallel requests cannot both answer the same question.
 */
public final class QuizSession implements Serializable {

    /** Where the questions come from. */
    static final String PRACTICE = "PRACTICE";
    static final String REVIEW = "REVIEW";

    /** The server side of one question: what the browser gets only after answering it. */
    static final class Item implements Serializable {
        private final int number;
        private final long bankId;
        private final int correctIndex;
        private final String explanation;
        private final int optionCount;
        /** The review item this question came from; null in practice. */
        private final Long reviewItemId;
        private boolean answered;
        private int chosenIndex = -1;
        private boolean correct;
        private int answeredCountAtAnswer;
        /** Where the review schedule put the question after its first answer; null before that and in practice. */
        private Integer box;
        private Instant nextDueAt;

        Item(int number, long bankId, int correctIndex, String explanation, int optionCount) {
            this(number, bankId, correctIndex, explanation, optionCount, null);
        }

        Item(int number, long bankId, int correctIndex, String explanation, int optionCount, Long reviewItemId) {
            this.reviewItemId = reviewItemId;
            this.number = number;
            this.bankId = bankId;
            this.correctIndex = correctIndex;
            this.explanation = explanation;
            this.optionCount = optionCount;
        }

        int number() {
            return number;
        }

        long bankId() {
            return bankId;
        }

        int correctIndex() {
            return correctIndex;
        }

        String explanation() {
            return explanation;
        }

        int optionCount() {
            return optionCount;
        }

        Long reviewItemId() {
            return reviewItemId;
        }

        Integer box() {
            return box;
        }

        Instant nextDueAt() {
            return nextDueAt;
        }
    }

    private final String id;
    private final String username;
    private final String source;
    private final String level;
    private final List<Item> items;

    QuizSession(String id, String username, String source, String level, List<Item> items) {
        this.id = id;
        this.username = username;
        this.source = source;
        this.level = level;
        this.items = List.copyOf(items);
    }

    String id() {
        return id;
    }

    String username() {
        return username;
    }

    String source() {
        return source;
    }

    String level() {
        return level;
    }

    int total() {
        return items.size();
    }

    /** The item with this 1-based number, or null. */
    Item item(int number) {
        return number >= 1 && number <= items.size() ? items.get(number - 1) : null;
    }

    /** What a question's first answer produced; a repeated answer gets exactly this again. */
    record Recorded(boolean first, boolean correct, int answeredCount) {
    }

    /**
     * Records the first answer of a question and returns it; a later call returns the stored first result and ignores
     * {@code chosen}. The check and the store are one synchronized step, so parallel requests agree on one result.
     */
    synchronized Recorded record(Item item, int chosen) {
        if (item.answered) {
            return new Recorded(false, item.correct, item.answeredCountAtAnswer);
        }
        item.answered = true;
        item.chosenIndex = chosen;
        item.correct = chosen == item.correctIndex;
        item.answeredCountAtAnswer = (int) items.stream().filter(i -> i.answered).count();
        return new Recorded(true, item.correct, item.answeredCountAtAnswer);
    }

    /** Keeps the schedule outcome of an item, so a repeated answer shows the same box and date. */
    synchronized void scheduled(Item item, int box, Instant nextDueAt) {
        item.box = box;
        item.nextDueAt = nextDueAt;
    }

    synchronized int answeredCount() {
        return (int) items.stream().filter(item -> item.answered).count();
    }
}
