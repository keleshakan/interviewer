package interviewer.inw.assessment;

import java.util.List;
import java.util.Map;

/**
 * The LeetCode-style difficulty of the coding question per level, and the algorithm patterns it can be built on.
 * {@link QuestionPlan} picks one pattern at random, so consecutive assessments get different kinds of problems
 * instead of whatever the model thinks of first.
 */
final class CodingPatterns {

    private static final Map<Seniority, String> DIFFICULTY = Map.of(
            Seniority.JUNIOR, "Easy",
            Seniority.MID, "Medium",
            Seniority.SENIOR, "Medium-hard");

    private static final Map<Seniority, List<String>> PATTERNS = Map.of(
            Seniority.JUNIOR, List.of(
                    "a single pass over an array with a running value",
                    "string manipulation (reversing, counting or comparing characters)",
                    "counting with a hash map",
                    "two pointers moving towards each other",
                    "a stack, such as matching brackets",
                    "prefix sums",
                    "sorting followed by a simple scan",
                    "simple math on integers (digits, divisibility)"),
            Seniority.MID, List.of(
                    "a sliding window",
                    "binary search on a sorted array",
                    "BFS or DFS on a grid",
                    "merging or sorting intervals",
                    "a heap for the top k elements",
                    "1D dynamic programming",
                    "backtracking that generates combinations",
                    "a hash map combined with prefix sums"),
            Seniority.SENIOR, List.of(
                    "2D dynamic programming",
                    "shortest paths in a weighted graph (Dijkstra)",
                    "topological sort of dependencies",
                    "union-find for connected groups",
                    "a monotonic stack",
                    "binary search on the answer",
                    "a trie of words",
                    "a greedy choice with a priority queue"));

    private CodingPatterns() {
    }

    /** "Easy", "Medium" or "Medium-hard". */
    static String difficulty(Seniority seniority) {
        return DIFFICULTY.get(seniority);
    }

    static List<String> forLevel(Seniority seniority) {
        return PATTERNS.get(seniority);
    }
}
