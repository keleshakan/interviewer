package interviewer.inw.grading;

import java.util.List;

/** Score formulas. Scores are computed here, not by the model, so they stay consistent between assessments. */
final class GradingScores {

    /** How much of a point's weight each verdict earns: identifying a problem without a fix earns most of it. */
    static final double PARTIAL_SHARE = 0.6;

    private GradingScores() {
    }

    /** The share of a point's weight a verdict earns; the one place that knows the partial share. */
    static double share(GradedItem.Verdict verdict) {
        return switch (verdict) {
            case COVERED -> 1.0;
            case PARTIAL -> PARTIAL_SHARE;
            case MISSED -> 0.0;
        };
    }

    /**
     * 0-100: the share of the weighted points (planted issues or rubric points) the answer covers, a covered point
     * counting fully and a partial one {@link #PARTIAL_SHARE}. 0 when there are no points.
     */
    static int open(List<GradedItem> items) {
        double total = 0;
        double earned = 0;
        for (GradedItem item : items) {
            int weight = Math.max(1, item.weight());
            total += weight;
            earned += weight * share(item.verdict());
        }
        return total == 0 ? 0 : (int) Math.round(100 * earned / total);
    }
}
