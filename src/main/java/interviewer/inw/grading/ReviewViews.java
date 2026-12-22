package interviewer.inw.grading;

import interviewer.inw.assessment.GeneratedAssessment.CodeReviewQuestion;
import interviewer.inw.assessment.GeneratedAssessment.DesignQuestion;
import interviewer.inw.assessment.GeneratedAssessment.ReviewIssue;
import interviewer.inw.assessment.GeneratedAssessment.RubricItem;
import interviewer.inw.learning.AnswerEvaluation;
import interviewer.inw.learning.AnswerType;
import interviewer.inw.learning.AssessmentPoints;
import interviewer.inw.learning.AssessmentResult;
import interviewer.inw.learning.GradingStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Builds the result panel's data from the stored question and grading. Pure: no database, no model. */
final class ReviewViews {

    private static final Logger log = LoggerFactory.getLogger(ReviewViews.class);

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private ReviewViews() {
    }

    /** The panel key of an answer type, or null when the type has no panel (older coding answers). */
    static AnswerType type(String key) {
        return switch (key == null ? "" : key) {
            case "review" -> AnswerType.CODE_REVIEW;
            case "design" -> AnswerType.DESIGN;
            default -> null;
        };
    }

    /** {@code evaluation} must be a code review or design answer that is not PENDING. */
    static ReviewView build(AssessmentResult result, AnswerEvaluation evaluation) {
        String key = EvaluationView.key(evaluation.getType());
        boolean done = evaluation.getStatus() == GradingStatus.DONE;
        // Verdicts exist only for a graded answer: a failed one shows its items without them.
        List<GradedItem> details = done ? readDetails(evaluation.getDetailsJson()) : List.of();
        String answer = evaluation.getAnswer() == null ? "" : evaluation.getAnswer();
        Integer score = done ? evaluation.getScore() : null;
        Integer points = done ? AssessmentPoints.answer(result, evaluation) : null;
        String feedback = done ? evaluation.getFeedback() : null;
        int max = AssessmentPoints.answerMax(result);

        if (evaluation.getType() == AnswerType.CODE_REVIEW) {
            CodeReviewQuestion q = read(evaluation.getProblemJson(), CodeReviewQuestion.class);
            if (q == null || q.issues() == null) {
                return unavailable(key, evaluation, answer, feedback, score, points, max);
            }
            return new ReviewView(key, evaluation.getStatus(), true, q.title(), q.context(), null, q.code(),
                    List.of(), answer, feedback, score, points, max, reviewItems(q, details), q.aiPrompt());
        }
        DesignQuestion q = read(evaluation.getProblemJson(), DesignQuestion.class);
        if (q == null || q.rubric() == null) {
            return unavailable(key, evaluation, answer, feedback, score, points, max);
        }
        return new ReviewView(key, evaluation.getStatus(), true, q.title(), null, q.scenario(), null,
                q.requirements() == null ? List.of() : q.requirements(), answer, feedback, score, points, max,
                designItems(q, details), null);
    }

    private static ReviewView unavailable(String key, AnswerEvaluation evaluation, String answer, String feedback,
                                          Integer score, Integer points, int max) {
        return new ReviewView(key, evaluation.getStatus(), false, null, null, null, null, List.of(), answer,
                feedback, score, points, max, List.of(), null);
    }

    private static List<ReviewView.Item> reviewItems(CodeReviewQuestion q, List<GradedItem> details) {
        // A list of another length cannot be matched to the issues; guessing would show wrong verdicts.
        boolean matches = details.size() == q.issues().size();
        List<ReviewView.Item> items = new ArrayList<>();
        for (int i = 0; i < q.issues().size(); i++) {
            ReviewIssue issue = q.issues().get(i);
            GradedItem found = matches ? details.get(i) : null;
            items.add(item(issue.category() + " · " + issue.location(), issue.category(), issue.location(),
                    line(q.code(), issue.location()), issue.description(), issue.fix(), 1, found, issue.promptGap()));
        }
        return items;
    }

    private static List<ReviewView.Item> designItems(DesignQuestion q, List<GradedItem> details) {
        boolean matches = details.size() == q.rubric().size();
        List<ReviewView.Item> items = new ArrayList<>();
        for (int i = 0; i < q.rubric().size(); i++) {
            RubricItem point = q.rubric().get(i);
            items.add(item(null, null, null, null, point.point(), null, Math.max(1, point.weight()),
                    matches ? details.get(i) : null, null));
        }
        return items;
    }

    private static ReviewView.Item item(String label, String category, String location, Integer line, String text,
                                        String fix, int weight, GradedItem found, String promptGap) {
        GradedItem.Verdict verdict = found == null ? null : found.verdict();
        Double earned = verdict == null ? null : Math.round(weight * GradingScores.share(verdict) * 10) / 10.0;
        return new ReviewView.Item(label, category, location, line, text, fix, weight, earned, verdict,
                verdict == null ? null : found.note(), promptGap);
    }

    /**
     * The 1-based number of the first line of {@code code} that has {@code location} as a whole identifier, or null.
     * A location is a method or field name, sometimes written as "findByName()" or "OrderService.findByName"; only
     * its last name is searched, and "find" does not match inside "findByName".
     */
    static Integer line(String code, String location) {
        String name = simpleName(location);
        if (code == null || name == null) {
            return null;
        }
        Pattern whole = Pattern.compile("(?<![\\p{L}\\p{N}_$])" + Pattern.quote(name) + "(?![\\p{L}\\p{N}_$])");
        String[] lines = code.split("\\R", -1);
        for (int i = 0; i < lines.length; i++) {
            if (whole.matcher(lines[i]).find()) {
                return i + 1;
            }
        }
        return null;
    }

    private static String simpleName(String location) {
        if (location == null) {
            return null;
        }
        String head = location.substring(0, location.indexOf('(') < 0 ? location.length() : location.indexOf('('));
        String[] parts = head.strip().split("[.#:\\s]+");
        String last = parts.length == 0 ? "" : parts[parts.length - 1];
        return last.isEmpty() ? null : last;
    }

    private static <T> T read(String json, Class<T> type) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return JSON.readValue(json, type);
        } catch (JacksonException e) {
            log.warn("The stored question of an answer could not be read", e);
            return null;
        }
    }

    private static List<GradedItem> readDetails(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<GradedItem> items = JSON.readValue(json, new TypeReference<List<GradedItem>>() { });
            return items == null || items.stream().anyMatch(i -> i == null || i.verdict() == null) ? List.of() : items;
        } catch (JacksonException e) {
            log.warn("The stored grading details of an answer could not be read", e);
            return List.of();
        }
    }
}
