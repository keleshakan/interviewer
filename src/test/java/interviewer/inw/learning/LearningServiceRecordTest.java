package interviewer.inw.learning;

import interviewer.inw.assessment.GeneratedAssessment.CodeReviewQuestion;
import interviewer.inw.assessment.GeneratedAssessment.DesignQuestion;
import interviewer.inw.assessment.GeneratedAssessment.ReviewIssue;
import interviewer.inw.assessment.GeneratedAssessment.RubricItem;
import interviewer.inw.assessment.Seniority;
import interviewer.inw.user.User;
import interviewer.inw.user.UserRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** What {@link LearningService#record} saves of the code review and design answers. */
class LearningServiceRecordTest {

    private static final CodeReviewQuestion REVIEW = new CodeReviewQuestion("Spring", "Order lookup", "context",
            "class OrderService {}", List.of(new ReviewIssue("SECURITY", "findByName", "SQL injection", "Bind it.")));
    private static final DesignQuestion DESIGN = new DesignQuestion("Architecture", "URL shortener", "scenario",
            List.of("Short links"), List.of(new RubricItem("Caches hot links", 3)));

    private final AssessmentResultRepository results = mock(AssessmentResultRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final LearningService service = new LearningService(results, null, users, Clock.systemUTC(), mock(ReviewScheduler.class));

    private AssessmentResult record(CodeReviewQuestion review, String reviewAnswer, String designAnswer) {
        when(users.findByUsername("alice")).thenReturn(Optional.of(new User("alice", "x")));
        when(results.save(any())).thenAnswer(i -> i.getArgument(0));
        service.record("alice", Seniority.MID, List.of(), review, reviewAnswer, DESIGN, designAnswer,
                new SectionSeconds(1, 2, 3), FocusLoss.NONE);
        ArgumentCaptor<AssessmentResult> saved = ArgumentCaptor.forClass(AssessmentResult.class);
        verify(results).save(saved.capture());
        return saved.getValue();
    }

    @Test
    void theReviewAndTheDesignArePendingWithTheirQuestion() {
        AssessmentResult result = record(REVIEW, "my review", "my design");
        List<AnswerEvaluation> evaluations = result.getEvaluations();

        assertThat(evaluations).extracting(AnswerEvaluation::getType)
                .containsExactly(AnswerType.CODE_REVIEW, AnswerType.DESIGN);
        assertThat(evaluations).extracting(AnswerEvaluation::getAnswer).containsExactly("my review", "my design");
        assertThat(evaluations).extracting(AnswerEvaluation::getStatus).containsOnly(GradingStatus.PENDING);
        // The hidden parts are kept, to be shown after grading.
        assertThat(evaluations.getFirst().getProblemJson()).contains("\"title\":\"Order lookup\"", "SQL injection");
        assertThat(evaluations.get(1).getProblemJson()).contains("\"title\":\"URL shortener\"", "Caches hot links");
        assertThat(evaluations).extracting(AnswerEvaluation::getDetailsJson).containsOnlyNulls();
    }

    @Test
    void theTimeUsedGoesIntoTheReviewAndDesignColumns() {
        AssessmentResult result = record(REVIEW, "r", "d");

        assertThat(result.getTimeUsed()).isEqualTo(new SectionSeconds(1, 2, 3));
    }

    @Test
    void aMissingAnswerIsSavedAsEmptyAndAMissingQuestionAsNull() {
        AssessmentResult result = record(null, null, "d");

        assertThat(result.getEvaluations().getFirst().getAnswer()).isEmpty();
        assertThat(result.getEvaluations().getFirst().getProblemJson()).isNull();
    }
}
