package interviewer.inw.learning;

import interviewer.inw.assessment.Seniority;
import interviewer.inw.user.User;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.transaction.support.TransactionOperations;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The item rules with an in-memory fake repository and a clock moved by hand. */
class ReviewSchedulerTest {

    private static final Instant T0 = Instant.parse("2026-12-22T10:00:00Z");
    private static final String OPTIONS = "[\"a\",\"b\",\"c\",\"d\"]";

    private final Map<String, ReviewItem> store = new HashMap<>();
    private final ReviewItemRepository repo = mock(ReviewItemRepository.class);
    private final MutableClock clock = new MutableClock(T0);
    private final ReviewScheduler scheduler = new ReviewScheduler(repo, clock, TransactionOperations.withoutTransaction());
    private final User user = new User("ada", "x");
    private long nextId = 100;

    ReviewSchedulerTest() {
        ReflectionTestUtils.setField(user, "id", 1L);
        when(repo.findByUserIdAndContentHash(anyLong(), anyString())).thenAnswer(i ->
                Optional.ofNullable(store.get(i.<String>getArgument(1))));
        when(repo.saveAndFlush(any())).thenAnswer(i -> {
            ReviewItem item = i.getArgument(0);
            store.put(item.getContentHash(), item);
            return item;
        });
    }

    private AssessmentResult result(Object[]... attempts) {
        AssessmentResult result = new AssessmentResult(user, Seniority.MID, 0, attempts.length, clock.instant());
        for (Object[] a : attempts) {
            QuestionAttempt attempt = new QuestionAttempt(1, "Collections", null, null, (String) a[0], "x", "a",
                    (Boolean) a[1], "why", (String) a[2]);
            ReflectionTestUtils.setField(attempt, "id", nextId++);
            result.addAttempt(attempt);
        }
        return result;
    }

    private ReviewItem item(String question) {
        return store.get(QuestionFingerprint.of(null, null, question));
    }

    @Test
    void aWrongQuestionCreatesAnItemInBoxOneDueTomorrow() {
        scheduler.afterRecord(user, result(new Object[]{"Q1?", false, OPTIONS}));

        ReviewItem item = item("Q1?");
        assertThat(item.getLeitnerBox()).isEqualTo(1);
        assertThat(item.getDueAt()).isEqualTo(T0.plus(Duration.ofDays(1)));
        assertThat(item.getTimesWrong()).isEqualTo(1);
        assertThat(item.getCreatedAt()).isEqualTo(T0);
    }

    @Test
    void aCorrectQuestionWithoutAnItemCreatesNothing() {
        scheduler.afterRecord(user, result(new Object[]{"Q1?", true, OPTIONS}));

        assertThat(store).isEmpty();
    }

    @Test
    void attemptsWithoutOptionsAreIgnored() {
        scheduler.afterRecord(user, result(new Object[]{"Old?", false, null}));

        assertThat(store).isEmpty();
    }

    @Test
    void missingTheSameQuestionAgainResetsItToBoxOneAndPointsAtTheNewAttempt() {
        scheduler.afterRecord(user, result(new Object[]{"Q1?", false, OPTIONS}));
        ReviewItem item = item("Q1?");
        ReflectionTestUtils.setField(item, "leitnerBox", 4);
        clock.advance(Duration.ofDays(2));

        AssessmentResult second = result(new Object[]{"  q1?  ", false, OPTIONS});
        scheduler.afterRecord(user, second);

        assertThat(store).hasSize(1);
        assertThat(item.getLeitnerBox()).isEqualTo(1);
        assertThat(item.getTimesWrong()).isEqualTo(2);
        assertThat(item.getAttemptId()).isEqualTo(second.getAttempts().getFirst().getId());
        assertThat(item.getDueAt()).isEqualTo(T0.plus(Duration.ofDays(3)));
    }

    @Test
    void aCorrectAnswerLaterAdvancesAnExistingItem() {
        scheduler.afterRecord(user, result(new Object[]{"Q1?", false, OPTIONS}));
        clock.advance(Duration.ofDays(2));

        scheduler.afterRecord(user, result(new Object[]{"Q1?", true, OPTIONS}));

        ReviewItem item = item("Q1?");
        assertThat(item.getLeitnerBox()).isEqualTo(2);
        assertThat(item.getTimesCorrect()).isEqualTo(1);
        assertThat(item.getDueAt()).isEqualTo(T0.plus(Duration.ofDays(2 + 3)));
    }

    @Test
    void aReviewAnswerAdvancesOrResetsTheOwnersItem() {
        scheduler.afterRecord(user, result(new Object[]{"Q1?", false, OPTIONS}));
        ReviewItem item = item("Q1?");
        ReflectionTestUtils.setField(item, "id", 7L);
        when(repo.findByIdAndUserId(7L, 1L)).thenReturn(Optional.of(item));
        clock.advance(Duration.ofDays(1));

        Leitner.Step up = scheduler.afterReviewAnswer(1L, 7L, true).orElseThrow();
        assertThat(up.box()).isEqualTo(2);
        assertThat(item.getLastReviewedAt()).isEqualTo(clock.instant());

        clock.advance(Duration.ofDays(3));
        Leitner.Step down = scheduler.afterReviewAnswer(1L, 7L, false).orElseThrow();
        assertThat(down.box()).isEqualTo(1);
        assertThat(item.getTimesWrong()).isEqualTo(2);
        // Someone else's id, or a deleted item, schedules nothing.
        assertThat(scheduler.afterReviewAnswer(2L, 7L, true)).isEmpty();
    }

    @Test
    void anItemThatIsNoLongerDueDoesNotAdvanceAgain() {
        scheduler.afterRecord(user, result(new Object[]{"Q1?", false, OPTIONS}));
        ReviewItem item = item("Q1?");
        ReflectionTestUtils.setField(item, "id", 7L);
        when(repo.findByIdAndUserId(7L, 1L)).thenReturn(Optional.of(item));
        clock.advance(Duration.ofDays(1));

        Leitner.Step first = scheduler.afterReviewAnswer(1L, 7L, true).orElseThrow();
        // The same question answered in a second session at the same moment.
        Leitner.Step second = scheduler.afterReviewAnswer(1L, 7L, true).orElseThrow();
        Leitner.Step wrongLater = scheduler.afterReviewAnswer(1L, 7L, false).orElseThrow();

        assertThat(first.box()).isEqualTo(2);
        assertThat(second).isEqualTo(first);
        assertThat(wrongLater).isEqualTo(first);
        assertThat(item.getTimesCorrect()).isEqualTo(1);
        assertThat(item.getTimesWrong()).isEqualTo(1);
    }

    @Test
    void anOptimisticLockFailureOnAReviewAnswerReturnsTheCurrentState() {
        ReviewItem item = new ReviewItem(user, "h", 1L, T0);
        ReflectionTestUtils.setField(item, "id", 7L);
        clock.advance(Duration.ofDays(1));
        when(repo.findByIdAndUserId(7L, 1L)).thenReturn(Optional.of(item));
        org.mockito.Mockito.doThrow(new ObjectOptimisticLockingFailureException(ReviewItem.class, 7L)).when(repo).saveAndFlush(any());

        Leitner.Step step = scheduler.afterReviewAnswer(1L, 7L, true).orElseThrow();

        // The in-memory change was never stored; the second read answers with what is there.
        assertThat(step.dueAt()).isNotNull();
    }

    @Test
    void aUniqueKeyRaceOnANewItemRetriesAsAnUpdateAndFailsNothing() {
        ReviewItem winner = new ReviewItem(user, QuestionFingerprint.of(null, null, "Q1?"), 5L, T0);
        // The first lookup sees no row, the insert loses the race, the retry finds the winner's row.
        when(repo.findByUserIdAndContentHash(anyLong(), anyString())).thenReturn(Optional.empty(), Optional.of(winner));
        org.mockito.Mockito.doThrow(new DataIntegrityViolationException("uk_review_items_user_hash"))
                .doAnswer(i -> i.getArgument(0)).when(repo).saveAndFlush(any());
        clock.advance(Duration.ofHours(1));

        AssessmentResult second = result(new Object[]{"Q1?", false, OPTIONS});
        scheduler.afterRecord(user, second);

        assertThat(winner.getTimesWrong()).isEqualTo(2);
        assertThat(winner.getAttemptId()).isEqualTo(second.getAttempts().getFirst().getId());
    }

    @Test
    void aFailingAttemptDoesNotStopTheOthersOrEscape() {
        org.mockito.Mockito.doThrow(new IllegalStateException("db down")).doAnswer(i -> i.getArgument(0))
                .when(repo).saveAndFlush(any());

        scheduler.afterRecord(user, result(new Object[]{"Q1?", false, OPTIONS}, new Object[]{"Q2?", false, OPTIONS}));

        org.mockito.Mockito.verify(repo, org.mockito.Mockito.times(2)).saveAndFlush(any());
    }

    @Test
    void anUnusableItemIsPushedAYearOutAndStopsCountingAsDue() {
        scheduler.afterRecord(user, result(new Object[]{"Q1?", false, OPTIONS}));
        ReviewItem item = item("Q1?");
        ReflectionTestUtils.setField(item, "id", 7L);
        when(repo.findByIdAndUserId(7L, 1L)).thenReturn(Optional.of(item));
        clock.advance(Duration.ofDays(2));

        scheduler.postponeUnusable(1L, 7L);

        assertThat(item.getDueAt()).isEqualTo(clock.instant().plus(Duration.ofDays(365)));
        assertThat(item.getLeitnerBox()).isEqualTo(1);
    }
}
