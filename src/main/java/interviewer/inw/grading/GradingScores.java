package interviewer.inw.grading;

/** Score formulas. Scores are computed here, not by the model, so they stay consistent between assessments. */
final class GradingScores {

    private GradingScores() {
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
