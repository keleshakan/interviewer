package interviewer.inw.grading;

import interviewer.inw.learning.GradingStatus;

import java.util.List;

/**
 * The problem, the candidate's code and the reference solution of each coding answer, for the solution panel.
 * Built only from the snapshot columns of the evaluation, so it has no field that could carry the harness or tests.
 *
 * @param solutions one per coding answer, in question order (older results have one)
 */
public record SolutionsView(List<Solution> solutions) {

    /**
     * @param key               "coding" or "coding2", as the result page names its parts
     * @param available         false when the result was saved before solutions were kept; then {@code problem} and
     *                          {@code referenceSolution} are null
     * @param referenceSolution null when the model gave none
     * @param verified          true when the question had tests, so the reference was run before
     */
    public record Solution(String key, GradingStatus status, boolean available, Problem problem, String yourCode,
                           String referenceSolution, boolean verified, Integer testsPassed, Integer testsTotal) {
    }

    public record Problem(String title, String difficulty, String description, List<Example> examples,
                          String constraints) {
    }

    public record Example(String input, String output) {
    }
}
