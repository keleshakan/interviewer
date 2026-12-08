package interviewer.inw.grading;

import java.util.List;
import java.util.Locale;

/** Score formulas. Scores are computed here, not by the model, so they stay consistent between assessments. */
final class GradingScores {

    /** How well a classic answer covers one expected key point. */
    enum Coverage {
        YES, PARTLY, NO;

        /** Unknown values count as not covered. */
        static Coverage from(String value) {
            if (value == null) {
                return NO;
            }
            return switch (value.trim().toLowerCase(Locale.ROOT)) {
                case "yes" -> YES;
                case "partly" -> PARTLY;
                default -> NO;
            };
        }
    }

    private GradingScores() {
    }

    /** 0-100: a covered point counts fully, a partly covered point half. */
    static int classic(List<Coverage> checks) {
        if (checks.isEmpty()) {
            return 0;
        }
        double points = checks.stream()
                .mapToDouble(c -> c == Coverage.YES ? 1 : c == Coverage.PARTLY ? 0.5 : 0)
                .sum();
        return (int) Math.round(100 * points / checks.size());
    }

    /**
     * 0-100: 80 points for passed tests plus 20 for the AI's 0-10 quality rating. Without tests
     * ({@code testsTotal} null or 0) the quality rating, which then also judges correctness, is the whole score.
     */
    static int coding(Integer testsPassed, Integer testsTotal, int quality) {
        int q = clamp(quality, 0, 10);
        if (testsTotal == null || testsTotal == 0) {
            return q * 10;
        }
        int passed = clamp(testsPassed == null ? 0 : testsPassed, 0, testsTotal);
        return (int) Math.round(80.0 * passed / testsTotal) + 2 * q;
    }

    /** 0-100 from the tests alone, for when the AI code review is not available. */
    static int testsOnly(int testsPassed, int testsTotal) {
        if (testsTotal <= 0) {
            return 0;
        }
        return (int) Math.round(100.0 * clamp(testsPassed, 0, testsTotal) / testsTotal);
    }

    static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
