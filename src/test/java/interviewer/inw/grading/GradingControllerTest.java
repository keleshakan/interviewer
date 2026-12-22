package interviewer.inw.grading;

import interviewer.inw.assessment.GeneratedAssessment.DesignQuestion;
import interviewer.inw.assessment.GeneratedAssessment.RubricItem;
import interviewer.inw.assessment.Seniority;
import interviewer.inw.learning.AnswerEvaluation;
import interviewer.inw.learning.AnswerType;
import interviewer.inw.learning.AssessmentResult;
import interviewer.inw.learning.AssessmentResultRepository;
import interviewer.inw.user.User;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.json.JsonMapper;

import java.security.Principal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The HTTP side of the result panel's endpoint, called directly like the other controller tests. */
class GradingControllerTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Instant NOW = Instant.parse("2026-12-22T10:00:00Z");
    private static final Principal ADA = () -> "ada";

    private final AssessmentResultRepository results = mock(AssessmentResultRepository.class);
    private final GradingController controller =
            new GradingController(new GradingService(null, null, results, Clock.systemUTC()));

    @Test
    void aGradedPartIsReturnedWithNoStore() {
        AnswerEvaluation design = design();
        design.completeOpen(100, "Great.", JSON.writeValueAsString(List.of(
                new GradedItem(null, "Caches hot links", null, 3, GradedItem.Verdict.COVERED, "Yes."))), NOW);
        when(results.findById(7L)).thenReturn(Optional.of(result(design)));

        ResponseEntity<ReviewView> response = controller.review(7L, "design", ADA);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getCacheControl()).contains("no-store");
        assertThat(response.getBody().items().getFirst().earned()).isEqualTo(3.0);
    }

    @Test
    void anUnknownOrForeignOrUnknownKeyIsNotFound() {
        when(results.findById(7L)).thenReturn(Optional.of(result(design())));

        assertThat(controller.review(8L, "design", ADA).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(controller.review(7L, "design", () -> "eve").getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(controller.review(7L, "classic", ADA).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void aPendingPartIsAConflictWithAMessageBodyFromTheControllerHandler() {
        when(results.findById(7L)).thenReturn(Optional.of(result(design())));

        ReviewNotReadyException thrown = null;
        try {
            controller.review(7L, "design", ADA);
        } catch (ReviewNotReadyException e) {
            thrown = e;
        }
        assertThat(thrown).isNotNull();

        ResponseEntity<Map<String, String>> response = controller.notReady(thrown);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody()).containsOnlyKeys("message").containsEntry("message",
                "This answer is still being graded. The details open when grading is finished.");
    }

    private static AnswerEvaluation design() {
        AnswerEvaluation design = new AnswerEvaluation(AnswerType.DESIGN, "my design");
        design.attachQuestion(JSON.writeValueAsString(new DesignQuestion("Architecture", "URL shortener", "Design it.",
                List.of("Short links"), List.of(new RubricItem("Caches hot links", 3)))));
        return design;
    }

    private static AssessmentResult result(AnswerEvaluation evaluation) {
        AssessmentResult result = new AssessmentResult(new User("ada", "x"), Seniority.MID, 6, 10, NOW);
        result.addEvaluation(evaluation);
        return result;
    }
}
