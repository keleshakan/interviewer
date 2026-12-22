package interviewer.inw.grading;

import interviewer.inw.assessment.GeneratedAssessment.CodeReviewQuestion;
import interviewer.inw.assessment.GeneratedAssessment.DesignQuestion;
import interviewer.inw.assessment.GeneratedAssessment.ReviewIssue;
import interviewer.inw.assessment.GeneratedAssessment.RubricItem;
import interviewer.inw.assessment.Seniority;
import interviewer.inw.grading.GradedItem.Verdict;
import interviewer.inw.learning.AnswerEvaluation;
import interviewer.inw.learning.AnswerType;
import interviewer.inw.learning.AssessmentResult;
import interviewer.inw.learning.GradingStatus;
import interviewer.inw.user.User;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The result panel's data: items, earned shares, lines and the states of older or failed answers. */
class ReviewViewsTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Instant NOW = Instant.parse("2026-12-22T10:00:00Z");

    private static final String CODE = """
            class OrderService {
                private final Repo repo;
                List<Order> findByName(String n) {
                    return repo.sql("select " + n);
                }
                List<Order> findAll() { return repo.all(); }
            }""";
    private static final CodeReviewQuestion REVIEW = new CodeReviewQuestion("Spring", "Order lookup",
            "A service that finds orders.", CODE,
            List.of(new ReviewIssue("SECURITY", "findByName", "Builds SQL from user input.", "Bind a parameter."),
                    new ReviewIssue("PERFORMANCE", "findAll", "Loads every order.", "Page the query."),
                    new ReviewIssue("BUG", "missingThing", "Not in the code.", "Remove it.")));
    private static final DesignQuestion DESIGN = new DesignQuestion("Architecture", "URL shortener",
            "Design a URL shortener.", List.of("Short links", "Many reads"),
            List.of(new RubricItem("Caches hot links", 3), new RubricItem("Explains the key scheme", 1),
                    new RubricItem("Plans expiry", 2)));

    @Test
    void aGradedReviewHasItsItemsInIssueOrderWithEarnedSharesAndLines() {
        AnswerEvaluation e = graded(AnswerType.CODE_REVIEW, "my review", REVIEW, 53, "Fine.",
                List.of(item("SECURITY · findByName", 1, Verdict.COVERED, "Found it."),
                        item("PERFORMANCE · findAll", 1, Verdict.PARTIAL, "No fix."),
                        item("BUG · missingThing", 1, Verdict.MISSED, null)));

        ReviewView view = ReviewViews.build(result(e), e);

        assertThat(view.key()).isEqualTo("review");
        assertThat(view.status()).isEqualTo(GradingStatus.DONE);
        assertThat(view.available()).isTrue();
        assertThat(view.title()).isEqualTo("Order lookup");
        assertThat(view.context()).isEqualTo("A service that finds orders.");
        assertThat(view.code()).isEqualTo(CODE);
        assertThat(view.scenario()).isNull();
        assertThat(view.requirements()).isEmpty();
        assertThat(view.answer()).isEqualTo("my review");
        assertThat(view.feedback()).isEqualTo("Fine.");
        assertThat(view.score()).isEqualTo(53);
        assertThat(view.points()).isEqualTo(16);
        assertThat(view.maxPoints()).isEqualTo(30);
        assertThat(view.items()).extracting(ReviewView.Item::location)
                .containsExactly("findByName", "findAll", "missingThing");
        assertThat(view.items()).extracting(ReviewView.Item::earned).containsExactly(1.0, 0.6, 0.0);
        assertThat(view.items()).extracting(ReviewView.Item::verdict)
                .containsExactly(Verdict.COVERED, Verdict.PARTIAL, Verdict.MISSED);
        assertThat(view.items()).extracting(ReviewView.Item::line).containsExactly(3, 6, null);
        ReviewView.Item first = view.items().getFirst();
        assertThat(first.label()).isEqualTo("SECURITY · findByName");
        assertThat(first.category()).isEqualTo("SECURITY");
        assertThat(first.text()).isEqualTo("Builds SQL from user input.");
        assertThat(first.fix()).isEqualTo("Bind a parameter.");
        assertThat(first.weight()).isEqualTo(1);
        assertThat(first.note()).isEqualTo("Found it.");
    }

    @Test
    void theAiPromptAndThePromptGapsAreMappedAndOlderRowsGiveNulls() {
        CodeReviewQuestion withGaps = new CodeReviewQuestion("Spring", "Order lookup", "Finds orders.", CODE,
                List.of(new ReviewIssue("API_MISUSE", "findByName", "d", "f", "Say it is multi-tenant."),
                        new ReviewIssue("EDGE_CASE", "findAll", "d", "f")),
                "Write an order service.");
        AnswerEvaluation e = graded(AnswerType.CODE_REVIEW, "r", withGaps, 50, "Ok.",
                List.of(item("API_MISUSE · findByName", 1, Verdict.COVERED, "n"),
                        item("EDGE_CASE · findAll", 1, Verdict.MISSED, "n")));
        ReviewView view = ReviewViews.build(result(e), e);

        assertThat(view.aiPrompt()).isEqualTo("Write an order service.");
        assertThat(view.items()).extracting(ReviewView.Item::promptGap).containsExactly("Say it is multi-tenant.", null);

        // Stored before the fields existed: no aiPrompt and no promptGap keys at all.
        AnswerEvaluation old = new AnswerEvaluation(AnswerType.CODE_REVIEW, "r");
        old.attachQuestion("{\"topic\":\"Spring\",\"title\":\"T\",\"context\":\"C\",\"code\":\"class A { void f() {} }\","
                + "\"issues\":[{\"category\":\"BUG\",\"location\":\"f\",\"description\":\"d\",\"fix\":\"x\"}]}");
        old.fail(NOW);
        ReviewView oldView = ReviewViews.build(result(old), old);
        assertThat(oldView.available()).isTrue();
        assertThat(oldView.aiPrompt()).isNull();
        assertThat(oldView.items()).extracting(ReviewView.Item::promptGap).containsOnlyNulls();
    }

    @Test
    void aDesignHasRubricItemsWithWeightedEarnedSharesAndNoCodeFields() {
        AnswerEvaluation e = graded(AnswerType.DESIGN, "my design", DESIGN, 62, "Solid.",
                List.of(item(null, 3, Verdict.PARTIAL, "Mentioned."), item(null, 1, Verdict.COVERED, "Yes."),
                        item(null, 2, Verdict.MISSED, "No.")));

        ReviewView view = ReviewViews.build(result(e), e);

        assertThat(view.key()).isEqualTo("design");
        assertThat(view.scenario()).isEqualTo("Design a URL shortener.");
        assertThat(view.requirements()).containsExactly("Short links", "Many reads");
        assertThat(view.context()).isNull();
        assertThat(view.code()).isNull();
        assertThat(view.items()).extracting(ReviewView.Item::weight).containsExactly(3, 1, 2);
        assertThat(view.items()).extracting(ReviewView.Item::earned).containsExactly(1.8, 1.0, 0.0);
        assertThat(view.items()).extracting(ReviewView.Item::label, ReviewView.Item::category,
                ReviewView.Item::location, ReviewView.Item::line, ReviewView.Item::fix)
                .containsOnly(org.assertj.core.groups.Tuple.tuple(null, null, null, null, null));
        assertThat(view.items().getFirst().text()).isEqualTo("Caches hot links");
    }

    @Test
    void aFailedAnswerShowsItsItemsWithoutVerdictsScoreOrFeedback() {
        AnswerEvaluation e = new AnswerEvaluation(AnswerType.CODE_REVIEW, "my review");
        e.attachQuestion(JSON.writeValueAsString(REVIEW));
        e.fail(NOW);

        ReviewView view = ReviewViews.build(result(e), e);

        assertThat(view.status()).isEqualTo(GradingStatus.FAILED);
        assertThat(view.available()).isTrue();
        assertThat(view.answer()).isEqualTo("my review");
        assertThat(view.score()).isNull();
        assertThat(view.points()).isNull();
        assertThat(view.feedback()).isNull();
        assertThat(view.maxPoints()).isEqualTo(30);
        assertThat(view.items()).hasSize(3);
        assertThat(view.items()).allSatisfy(i -> {
            assertThat(i.verdict()).isNull();
            assertThat(i.note()).isNull();
            assertThat(i.earned()).isNull();
        });
        assertThat(view.items().getFirst().line()).isEqualTo(3);
    }

    @Test
    void anOlderAnswerWithoutAStoredQuestionIsUnavailableButKeepsTheAnswer() {
        AnswerEvaluation e = new AnswerEvaluation(AnswerType.DESIGN, "my design");
        e.completeOpen(50, "Ok.", null, NOW);

        ReviewView view = ReviewViews.build(result(e), e);

        assertUnavailable(view, "my design");
        assertThat(view.score()).isEqualTo(50);
    }

    @Test
    void anUnreadableStoredQuestionIsUnavailableWithoutAnException() {
        AnswerEvaluation e = new AnswerEvaluation(AnswerType.CODE_REVIEW, "my review");
        e.attachQuestion("{not json");
        e.fail(NOW);

        assertUnavailable(ReviewViews.build(result(e), e), "my review");
    }

    @Test
    void aQuestionOfTheOtherKindIsUnavailable() {
        // A coding problem (or anything else) stored where a review is expected has no issues list.
        AnswerEvaluation e = new AnswerEvaluation(AnswerType.CODE_REVIEW, "x");
        e.attachQuestion("{\"title\":\"Old coding problem\"}");
        e.fail(NOW);

        assertUnavailable(ReviewViews.build(result(e), e), "x");
    }

    @Test
    void missingOrWrongLengthDetailsGiveItemsWithoutVerdictsAndNoShifting() {
        AnswerEvaluation missing = graded(AnswerType.CODE_REVIEW, "a", REVIEW, 10, "f", null);
        AnswerEvaluation tooShort = graded(AnswerType.CODE_REVIEW, "a", REVIEW, 10, "f",
                List.of(item("x", 1, Verdict.COVERED, "n")));
        AnswerEvaluation unreadable = graded(AnswerType.CODE_REVIEW, "a", REVIEW, 10, "f", null);
        unreadable.completeOpen(10, "f", "[{broken", NOW);

        for (AnswerEvaluation e : List.of(missing, tooShort, unreadable)) {
            ReviewView view = ReviewViews.build(result(e), e);
            assertThat(view.available()).isTrue();
            assertThat(view.items()).hasSize(3);
            assertThat(view.items()).allSatisfy(i -> {
                assertThat(i.verdict()).isNull();
                assertThat(i.note()).isNull();
                assertThat(i.earned()).isNull();
            });
        }
    }

    @Test
    void theAnswerIsAnEmptyStringWhenNoneWasSubmitted() {
        AnswerEvaluation e = new AnswerEvaluation(AnswerType.CODE_REVIEW, null);
        e.attachQuestion(JSON.writeValueAsString(REVIEW));
        e.fail(NOW);

        assertThat(ReviewViews.build(result(e), e).answer()).isEmpty();
    }

    @Test
    void theJsonHasTheContractFieldsAndNothingStored() {
        AnswerEvaluation e = graded(AnswerType.CODE_REVIEW, "my review", REVIEW, 80, "Fine.",
                List.of(item("SECURITY · findByName", 1, Verdict.COVERED, "n"),
                        item("PERFORMANCE · findAll", 1, Verdict.COVERED, "n"),
                        item("BUG · missingThing", 1, Verdict.COVERED, "n")));

        var tree = JSON.readTree(JSON.writeValueAsString(ReviewViews.build(result(e), e)));

        assertThat(tree.propertyNames()).containsExactlyInAnyOrder("key", "status", "available", "title", "context",
                "scenario", "code", "requirements", "answer", "feedback", "score", "points", "maxPoints", "items",
                "aiPrompt");
        assertThat(tree.get("status").asString()).isEqualTo("DONE");
        assertThat(tree.get("items").get(0).propertyNames()).containsExactlyInAnyOrder("label", "category",
                "location", "line", "text", "fix", "weight", "earned", "verdict", "note", "promptGap");
        assertThat(tree.get("items").get(0).get("verdict").asString()).isEqualTo("COVERED");
        assertThat(tree.get("items").get(0).get("earned").asDouble()).isEqualTo(1.0);
        assertThat(tree.toString()).doesNotContain("problemJson", "detailsJson");
    }

    @Test
    void theLineIsTheFirstLineWithTheLocationAsAWholeIdentifier() {
        String code = "class A {\n  int count;\n  void find() {}\n  void findByName() {}\n  void findByName2() {}\n}";
        assertThat(ReviewViews.line(code, "find")).isEqualTo(3);
        assertThat(ReviewViews.line(code, "findByName")).isEqualTo(4);
        assertThat(ReviewViews.line(code, "count")).isEqualTo(2);
        // A field name.
        assertThat(ReviewViews.line("int total;\nint totalCount;", "totalCount")).isEqualTo(2);
        // A longer identifier does not match: "find" is only inside findAll and refind.
        assertThat(ReviewViews.line("void findAll() {}\nvoid refind() {}", "find")).isNull();
        // First occurrence wins, a call before the declaration included.
        assertThat(ReviewViews.line("x = findByName();\nvoid findByName() {}", "findByName")).isEqualTo(1);
    }

    @Test
    void locationsWithParametersOrAClassNameAreReducedToTheirLastName() {
        String code = "class OrderService {\n  void findByName(String n) {}\n}";
        assertThat(ReviewViews.line(code, "findByName()")).isEqualTo(2);
        assertThat(ReviewViews.line(code, "findByName(String)")).isEqualTo(2);
        assertThat(ReviewViews.line(code, "OrderService.findByName")).isEqualTo(2);
        assertThat(ReviewViews.line(code, "OrderService#findByName()")).isEqualTo(2);
        assertThat(ReviewViews.line(code, "OrderService")).isEqualTo(1);
    }

    @Test
    void aMissingLocationOrCodeGivesNoLine() {
        assertThat(ReviewViews.line("void a() {}", "b")).isNull();
        assertThat(ReviewViews.line("void a() {}", null)).isNull();
        assertThat(ReviewViews.line("void a() {}", "")).isNull();
        assertThat(ReviewViews.line("void a() {}", "()")).isNull();
        assertThat(ReviewViews.line(null, "a")).isNull();
        // Regex characters in a location are taken literally.
        assertThat(ReviewViews.line("a.b\nab", "a*")).isNull();
        // Windows line endings count lines once.
        assertThat(ReviewViews.line("one\r\ntwo\r\nthree", "three")).isEqualTo(3);
    }

    private static void assertUnavailable(ReviewView view, String answer) {
        assertThat(view.available()).isFalse();
        assertThat(view.title()).isNull();
        assertThat(view.context()).isNull();
        assertThat(view.scenario()).isNull();
        assertThat(view.code()).isNull();
        assertThat(view.requirements()).isEmpty();
        assertThat(view.items()).isEmpty();
        assertThat(view.answer()).isEqualTo(answer);
    }

    static AnswerEvaluation graded(AnswerType type, String answer, Object question, int score, String feedback,
                                   List<GradedItem> details) {
        AnswerEvaluation e = new AnswerEvaluation(type, answer);
        e.attachQuestion(JSON.writeValueAsString(question));
        e.completeOpen(score, feedback, details == null ? null : JSON.writeValueAsString(details), NOW);
        return e;
    }

    static GradedItem item(String label, int weight, Verdict verdict, String note) {
        return new GradedItem(label, "text", "expected", weight, verdict, note);
    }

    static AssessmentResult result(AnswerEvaluation... evaluations) {
        AssessmentResult result = new AssessmentResult(new User("ada", "x"), Seniority.MID, 6, 10, NOW);
        for (AnswerEvaluation e : evaluations) {
            result.addEvaluation(e);
        }
        return result;
    }
}
