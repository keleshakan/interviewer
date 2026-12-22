package interviewer.inw.learning;

import interviewer.inw.assessment.GeneratedAssessment.MultipleChoiceQuestion;
import interviewer.inw.assessment.Seniority;
import interviewer.inw.user.User;
import interviewer.inw.user.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** {@link LearningService#record} feeds the review schedule: wrong and unanswered questions only. */
class LearningServiceReviewTest {

    private static final Instant NOW = Instant.parse("2026-12-22T10:00:00Z");

    private final AssessmentResultRepository results = mock(AssessmentResultRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final ReviewItemRepository items = mock(ReviewItemRepository.class);
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final LearningService service = new LearningService(results, null, users, clock,
            new ReviewScheduler(items, clock, org.springframework.transaction.support.TransactionOperations.withoutTransaction()));

    private static GradedQuestion graded(int n, Integer answer, boolean correct) {
        return new GradedQuestion(new MultipleChoiceQuestion("Collections", null, null, "Question " + n + "?",
                List.of("a", "b", "c", "d"), 0, "why"), answer, correct);
    }

    @Test
    void onlyWrongAndUnansweredQuestionsCreateItemsAndOneAdvancesAnExistingItem() {
        User ada = new User("ada", "x");
        ReflectionTestUtils.setField(ada, "id", 1L);
        when(users.findByUsername("ada")).thenReturn(Optional.of(ada));
        when(results.save(any())).thenAnswer(i -> {
            AssessmentResult saved = i.getArgument(0);
            long id = 10;
            for (QuestionAttempt attempt : saved.getAttempts()) {
                ReflectionTestUtils.setField(attempt, "id", id++);
            }
            return saved;
        });
        when(items.findByUserIdAndContentHash(anyLong(), anyString())).thenReturn(Optional.empty());
        // Question 4 was missed before: the correct answer now advances it.
        ReviewItem existing = new ReviewItem(ada, QuestionFingerprint.of(null, null, "Question 4?"), 1L, NOW);
        when(items.findByUserIdAndContentHash(1L, QuestionFingerprint.of(null, null, "Question 4?")))
                .thenReturn(Optional.of(existing));

        service.record("ada", Seniority.MID, List.of(graded(1, 0, true), graded(2, 1, false), graded(3, null, false),
                graded(4, 0, true)), null, null, null, "d", new SectionSeconds(1, 2, 3), FocusLoss.NONE);

        verify(items, times(3)).saveAndFlush(any(ReviewItem.class));
        verify(items).findByUserIdAndContentHash(1L, QuestionFingerprint.of(null, null, "Question 1?"));
        assertThat(existing.getLeitnerBox()).isEqualTo(2);
        assertThat(existing.getTimesCorrect()).isEqualTo(1);
    }

    @Test
    void aSubmitWithoutMultipleChoiceTouchesNoItems() {
        when(users.findByUsername("ada")).thenReturn(Optional.of(new User("ada", "x")));
        when(results.save(any())).thenAnswer(i -> i.getArgument(0));

        service.record("ada", Seniority.MID, List.of(), null, null, null, "d", new SectionSeconds(1, 2, 3),
                FocusLoss.NONE);

        verify(items, never()).saveAndFlush(any());
    }
}
