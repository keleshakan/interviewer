package interviewer.inw.learning;

import java.time.Instant;
import java.util.List;

/**
 * What the dashboard and the review page show: how many questions are due, how many exist, when the next one falls due
 * and how many sit in each of the five boxes.
 *
 * @param nextDueAt the earliest due time still in the future; null when there is none
 */
public record ReviewSummary(long dueCount, long totalCount, Instant nextDueAt, List<Integer> boxes) {
}
