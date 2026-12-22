package interviewer.inw.grading;

import interviewer.inw.learning.GradingStatus;

import java.util.List;

/**
 * One graded code review or design answer for the result panel: the question as asked, the candidate's own answer and
 * what the grading found for each planted issue or rubric point. Built only from what is stored with the answer.
 *
 * @param key          "review" or "design"
 * @param status       DONE or FAILED; a PENDING answer is not shown at all
 * @param available    false for older results whose question was not stored; then the question fields are null and
 *                     {@code items} is empty, but {@code answer} is still set
 * @param title        the question's title
 * @param context      review only: what the code is for
 * @param scenario     design only: the scenario
 * @param code         review only: the exact code that was shown
 * @param requirements design only: the requirements; empty for a review
 * @param answer       the candidate's answer, empty when none was submitted
 * @param feedback     the grader's overall feedback; null when FAILED
 * @param score        the grading score, 0-100; null when FAILED
 * @param points       the points of this answer; null when FAILED
 * @param maxPoints    the highest points of this answer
 * @param items        the planted issues or rubric points in question order
 * @param aiPrompt     review only: the request the developer gave the AI assistant; null for a design or an older
 *                     result
 */
public record ReviewView(String key, GradingStatus status, boolean available, String title, String context,
                         String scenario, String code, List<String> requirements, String answer, String feedback,
                         Integer score, Integer points, int maxPoints, List<Item> items, String aiPrompt) {

    /**
     * @param label    review only: "CATEGORY · location"; null for a rubric point
     * @param category review only
     * @param location review only: the method or field the issue is in
     * @param line     review only: 1-based line of the code where {@code location} first appears; null if not found
     * @param text     the planted issue or the rubric point
     * @param fix      review only: the expected fix
     * @param weight   1 for an issue; 1-3 for a rubric point
     * @param earned   the weight times the share of the verdict, one decimal; null without a verdict
     * @param verdict  null when the answer could not be graded, or the grading details are missing
     * @param note     the grader's one-sentence reason; null without a verdict
     * @param promptGap review only: what the developer's request to the AI assistant left out; never scored; null for
     *                 older results and rubric points
     */
    public record Item(String label, String category, String location, Integer line, String text, String fix,
                       int weight, Double earned, GradedItem.Verdict verdict, String note, String promptGap) {
    }
}
