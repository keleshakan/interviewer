package interviewer.inw.assessment;

import java.util.List;
import java.util.Map;

/**
 * The LeetCode-style difficulty of the coding question per level, and the algorithm patterns it can be built on.
 * {@link QuestionPlan} picks one pattern at random, so consecutive assessments get different kinds of problems
 * instead of whatever the model thinks of first.
 */
final class CodingPatterns {

    /**
     * @param name        a short stable label (what the question bank and the learning statistics group by)
     * @param description the wording of the prompt; changing it changes what the model is asked
     */
    record CodingPattern(String name, String description) {
    }

    private static final Map<Seniority, String> DIFFICULTY = Map.of(
            Seniority.JUNIOR, "Easy",
            Seniority.MID, "Medium",
            Seniority.SENIOR, "Medium-hard");

    private static final Map<Seniority, List<CodingPattern>> PATTERNS = Map.of(
            Seniority.JUNIOR, List.of(
                    new CodingPattern("Running value", "a single pass over an array with a running value"),
                    new CodingPattern("String manipulation",
                            "string manipulation (reversing, counting or comparing characters)"),
                    new CodingPattern("Hash map counting", "counting with a hash map"),
                    new CodingPattern("Two pointers", "two pointers moving towards each other"),
                    new CodingPattern("Stack", "a stack, such as matching brackets"),
                    new CodingPattern("Prefix sums", "prefix sums"),
                    new CodingPattern("Sort and scan", "sorting followed by a simple scan"),
                    new CodingPattern("Integer math", "simple math on integers (digits, divisibility)")),
            Seniority.MID, List.of(
                    new CodingPattern("Sliding window", "a sliding window"),
                    new CodingPattern("Binary search", "binary search on a sorted array"),
                    new CodingPattern("Grid BFS/DFS", "BFS or DFS on a grid"),
                    new CodingPattern("Intervals", "merging or sorting intervals"),
                    new CodingPattern("Top-k heap", "a heap for the top k elements"),
                    new CodingPattern("1D dynamic programming", "1D dynamic programming"),
                    new CodingPattern("Backtracking", "backtracking that generates combinations"),
                    new CodingPattern("Hash map with prefix sums", "a hash map combined with prefix sums")),
            Seniority.SENIOR, List.of(
                    new CodingPattern("2D dynamic programming", "2D dynamic programming"),
                    new CodingPattern("Dijkstra", "shortest paths in a weighted graph (Dijkstra)"),
                    new CodingPattern("Topological sort", "topological sort of dependencies"),
                    new CodingPattern("Union-find", "union-find for connected groups"),
                    new CodingPattern("Monotonic stack", "a monotonic stack"),
                    new CodingPattern("Binary search on the answer", "binary search on the answer"),
                    new CodingPattern("Trie", "a trie of words"),
                    new CodingPattern("Greedy with priority queue", "a greedy choice with a priority queue")));

    private CodingPatterns() {
    }

    /** "Easy", "Medium" or "Medium-hard". */
    static String difficulty(Seniority seniority) {
        return DIFFICULTY.get(seniority);
    }

    static List<CodingPattern> forLevel(Seniority seniority) {
        return PATTERNS.get(seniority);
    }
}
