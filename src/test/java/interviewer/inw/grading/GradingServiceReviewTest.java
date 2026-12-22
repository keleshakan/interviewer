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
import interviewer.inw.learning.AssessmentResultRepository;
import interviewer.inw.learning.GradingStatus;
import interviewer.inw.user.User;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Who may open the details of a graded answer, and when. */
class GradingServiceReviewTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Instant NOW = Instant.parse("2026-12-22T10:00:00Z");
    private static final CodeReviewQuestion REVIEW = new CodeReviewQuestion("Spring", "Order lookup", "Finds orders.",
            "List<Order> findAll() { }",
            List.of(new ReviewIssue("PERFORMANCE", "findAll", "Loads every order.", "Page the query.")));
    private static final DesignQuestion DESIGN = new DesignQuestion("Architecture", "URL shortener", "Design it.",
            List.of("Short links"), List.of(new RubricItem("Caches hot links", 3)));

    private final AssessmentResultRepository results = mock(AssessmentResultRepository.class);
    private final GradingService service = new GradingService(null, null, results, Clock.systemUTC());

    @Test
    void theOwnerOpensAGradedPartAndTheOtherPartIsStillPending() {
        AnswerEvaluation review = new AnswerEvaluation(AnswerType.CODE_REVIEW, "my review");
        review.attachQuestion(JSON.writeValueAsString(REVIEW));
        review.completeOpen(60, "Ok.", JSON.writeValueAsString(List.of(
                new GradedItem("PERFORMANCE · findAll", "Loads every order.", "Page the query.", 1, Verdict.PARTIAL,
                        "No fix."))), NOW);
        AnswerEvaluation design = new AnswerEvaluation(AnswerType.DESIGN, "my design");
        design.attachQuestion(JSON.writeValueAsString(DESIGN));
        when(results.findById(7L)).thenReturn(Optional.of(result(review, design)));

        ReviewView view = service.review(7L, "review", "ada").orElseThrow();

        assertThat(view.status()).isEqualTo(GradingStatus.DONE);
        assertThat(view.answer()).isEqualTo("my review");
        assertThat(view.points()).isEqualTo(18);
        assertThat(view.items().getFirst().earned()).isEqualTo(0.6);
        assertThat(view.items().getFirst().line()).isEqualTo(1);
        assertThatThrownBy(() -> service.review(7L, "design", "ada")).isInstanceOf(ReviewNotReadyException.class)
                .hasMessage("This answer is still being graded. The details open when grading is finished.");
    }

    @Test
    void aFailedPartCanBeOpened() {
        AnswerEvaluation design = new AnswerEvaluation(AnswerType.DESIGN, "my design");
        design.attachQuestion(JSON.writeValueAsString(DESIGN));
        design.fail(NOW);
        when(results.findById(7L)).thenReturn(Optional.of(result(design)));

        ReviewView view = service.review(7L, "design", "ada").orElseThrow();

        assertThat(view.status()).isEqualTo(GradingStatus.FAILED);
        assertThat(view.items()).hasSize(1);
        assertThat(view.items().getFirst().verdict()).isNull();
    }

    @Test
    void anotherUsersResultAnUnknownIdAnUnknownKeyAndAMissingPartAreAllEmpty() {
        AnswerEvaluation coding = new AnswerEvaluation(AnswerType.CODING, "code");
        coding.complete(80, "Good.", NOW);
        AnswerEvaluation review = new AnswerEvaluation(AnswerType.CODE_REVIEW, "r");
        review.attachQuestion(JSON.writeValueAsString(REVIEW));
        review.fail(NOW);
        when(results.findById(1L)).thenReturn(Optional.of(result(review)));
        when(results.findById(2L)).thenReturn(Optional.of(result(coding)));
        when(results.findById(3L)).thenReturn(Optional.empty());

        assertThat(service.review(1L, "review", "eve")).as("another user's result").isEmpty();
        assertThat(service.review(3L, "review", "ada")).as("unknown id").isEmpty();
        assertThat(service.review(1L, "coding", "ada")).as("coding has no panel").isEmpty();
        assertThat(service.review(1L, "nonsense", "ada")).isEmpty();
        assertThat(service.review(1L, null, "ada")).isEmpty();
        assertThat(service.review(1L, "design", "ada")).as("no design answer").isEmpty();
        assertThat(service.review(2L, "review", "ada")).as("coding-only result").isEmpty();
        assertThat(service.review(2L, "design", "ada")).isEmpty();
    }

    @Test
    void aPendingPartIsRefusedToTheOwnerButAnotherUserGetsNothingAtAll() {
        AnswerEvaluation review = new AnswerEvaluation(AnswerType.CODE_REVIEW, "r");
        review.attachQuestion(JSON.writeValueAsString(REVIEW));
        when(results.findById(7L)).thenReturn(Optional.of(result(review)));

        assertThatThrownBy(() -> service.review(7L, "review", "ada")).isInstanceOf(ReviewNotReadyException.class);
        // Not the owner: 404 first, so a pending result cannot be told apart from a missing one.
        assertThat(service.review(7L, "review", "eve")).isEmpty();
    }

    private static AssessmentResult result(AnswerEvaluation... evaluations) {
        AssessmentResult result = new AssessmentResult(new User("ada", "x"), Seniority.MID, 6, 10, NOW);
        for (AnswerEvaluation e : evaluations) {
            result.addEvaluation(e);
        }
        return result;
    }
}
