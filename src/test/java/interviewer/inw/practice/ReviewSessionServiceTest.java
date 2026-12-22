package interviewer.inw.practice;

import interviewer.inw.learning.Leitner;
import interviewer.inw.learning.QuestionAttempt;
import interviewer.inw.learning.QuestionAttemptRepository;
import interviewer.inw.learning.ReviewItem;
import interviewer.inw.learning.ReviewItemRepository;
import interviewer.inw.learning.ReviewScheduler;
import interviewer.inw.user.UnknownUserException;
import interviewer.inw.user.User;
import interviewer.inw.user.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ReviewSessionServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-22T10:00:00Z");
    private static final String OPTIONS = "[\"opt a\",\"opt b\",\"opt c\",\"opt d\"]";

    private final ReviewItemRepository items = mock(ReviewItemRepository.class);
    private final QuestionAttemptRepository attempts = mock(QuestionAttemptRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final ReviewScheduler scheduler = mock(ReviewScheduler.class);
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final List<ReviewItem> due = new ArrayList<>();
    private final List<QuestionAttempt> snapshots = new ArrayList<>();
    private final ReviewSessionService service = new ReviewSessionService(items, attempts, users, scheduler, clock, 30);

    ReviewSessionServiceTest() {
        User ada = new User("ada", "x");
        ReflectionTestUtils.setField(ada, "id", 1L);
        when(users.findByUsername("ada")).thenReturn(Optional.of(ada));
        when(items.findDue(eq(1L), eq(NOW), any(Pageable.class))).thenAnswer(i -> List.copyOf(due));
        when(attempts.findByIdsForUser(anyList(), eq(1L))).thenAnswer(i -> List.copyOf(snapshots));
        when(scheduler.afterReviewAnswer(anyLong(), anyLong(), anyBoolean()))
                .thenReturn(Optional.of(new Leitner.Step(2, NOW.plusSeconds(3 * 86400))));
    }

    /** Adds a due item with its attempt; {@code options} may be broken on purpose. */
    private void due(long id, String options, String correctAnswer) {
        ReviewItem item = mock(ReviewItem.class);
        when(item.getId()).thenReturn(id);
        when(item.getAttemptId()).thenReturn(id + 1000);
        due.add(item);
        QuestionAttempt attempt = new QuestionAttempt(1, "Collections", null, "", "Question " + id + "?", "x",
                correctAnswer, false, "Why " + id, options);
        ReflectionTestUtils.setField(attempt, "id", id + 1000);
        snapshots.add(attempt);
    }

    private void due(long id) {
        due(id, OPTIONS, "opt c");
    }

    @Test
    void rebuildsTheQuestionFromTheSnapshotWithTheCorrectOptionFoundByText() {
        due(1);

        ReviewSessionService.Started started = service.start("ada", 5);

        QuizView view = started.view();
        assertThat(view.source()).isEqualTo("REVIEW");
        assertThat(view.level()).isNull();
        assertThat(view.requested()).isEqualTo(5);
        assertThat(view.served()).isEqualTo(1);
        assertThat(view.shortfall()).isTrue();
        assertThat(view.message()).isEqualTo("Only 1 question is due for review.");
        QuizView.QuizQuestionView q = view.questions().getFirst();
        assertThat(q.number()).isEqualTo(1);
        assertThat(q.question()).isEqualTo("Question 1?");
        assertThat(q.scenario()).isNull();
        assertThat(q.code()).isNull();
        assertThat(q.options()).containsExactlyInAnyOrder("opt a", "opt b", "opt c", "opt d");
        QuizSession.Item item = started.session().item(1);
        assertThat(q.options().get(item.correctIndex())).isEqualTo("opt c");
        assertThat(item.explanation()).isEqualTo("Why 1");
    }

    @Test
    void servesDueItemsInTheOrderTheRepositoryGivesAndStopsAtTheCount() {
        for (long id = 1; id <= 6; id++) {
            due(id);
        }

        QuizView view = service.start("ada", 3).view();

        assertThat(view.questions()).extracting(QuizView.QuizQuestionView::question)
                .containsExactly("Question 1?", "Question 2?", "Question 3?");
        assertThat(view.shortfall()).isFalse();
        assertThat(view.message()).isNull();
        // The default count is 10.
        assertThat(service.start("ada", null).view().questions()).hasSize(6);
    }

    @Test
    void nothingDueIs409WithItsCode() {
        assertThatThrownBy(() -> service.start("ada", 5)).isInstanceOfSatisfying(PracticeException.class, e -> {
            assertThat(e.status()).isEqualTo(409);
            assertThat(e.code()).isEqualTo("NOTHING_DUE");
            assertThat(e.getMessage()).isEqualTo("Nothing is due for review right now.");
        });
    }

    @Test
    void brokenSnapshotsAreSkippedAndTheNextItemTakesTheirPlace() {
        due(1, null, "opt c");
        due(2, "not json", "opt c");
        due(3, "[\"opt a\",\"opt b\",\"opt c\"]", "opt c");
        due(4, OPTIONS, "something else");
        due(5, "[\"opt a\",\"opt a\",\"opt c\",\"opt d\"]", "opt c");
        due(6);
        // An item whose attempt row is gone.
        ReviewItem orphan = mock(ReviewItem.class);
        when(orphan.getId()).thenReturn(99L);
        when(orphan.getAttemptId()).thenReturn(4242L);
        due.add(1, orphan);

        QuizView view = service.start("ada", 2).view();

        assertThat(view.served()).isEqualTo(1);
        assertThat(view.questions().getFirst().question()).isEqualTo("Question 6?");
    }

    @Test
    void unusableItemsArePostponedOnceSoTheNextStartDoesNotSeeThemAgain() {
        due(1, "not json", "opt c");
        due(2);
        // The real postpone moves the item out of the due list; the fake does the same to the list.
        org.mockito.Mockito.doAnswer(i -> {
                    due.removeIf(item -> item.getId().equals(i.getArgument(1)));
                    return null;
                })
                .when(scheduler).postponeUnusable(anyLong(), anyLong());

        QuizView first = service.start("ada", 5).view();

        assertThat(first.questions()).extracting(QuizView.QuizQuestionView::question).containsExactly("Question 2?");
        verify(scheduler).postponeUnusable(1L, 1L);
        verify(scheduler, never()).postponeUnusable(1L, 2L);
        assertThat(due).hasSize(1);
        service.start("ada", 5);
        verify(scheduler, times(1)).postponeUnusable(anyLong(), anyLong());
    }

    @Test
    void aFailingPostponeDoesNotBreakTheStart() {
        due(1, null, "opt c");
        due(2);
        org.mockito.Mockito.doThrow(new IllegalStateException("db")).when(scheduler).postponeUnusable(anyLong(), anyLong());

        assertThat(service.start("ada", 5).view().served()).isEqualTo(1);
    }

    @Test
    void aFailingScheduleUpdateStillReturnsTheAnswerAndTheRepeatTriesTheScheduleAgain() {
        due(1);
        QuizSession session = service.start("ada", 1).session();
        int right = session.item(1).correctIndex();
        when(scheduler.afterReviewAnswer(anyLong(), anyLong(), anyBoolean()))
                .thenThrow(new IllegalStateException("db down"))
                .thenReturn(Optional.of(new Leitner.Step(2, NOW.plusSeconds(3 * 86400))));

        QuizView.ReviewAnswerResult first = service.answer(session, "ada", session.id(), 1, right);

        assertThat(first.correct()).isTrue();
        assertThat(first.explanation()).isEqualTo("Why 1");
        assertThat(first.box()).isNull();
        assertThat(first.nextDueAt()).isNull();

        QuizView.ReviewAnswerResult repeat = service.answer(session, "ada", session.id(), 1, (right + 1) % 4);

        // The first answer still stands; only the missing schedule is filled in.
        assertThat(repeat.correct()).isTrue();
        assertThat(repeat.box()).isEqualTo(2);
        verify(scheduler, times(2)).afterReviewAnswer(1L, 1L, true);
    }

    @Test
    void onlyBrokenItemsIsNothingDue() {
        due(1, null, "opt c");

        assertThatThrownBy(() -> service.start("ada", 5)).isInstanceOfSatisfying(PracticeException.class,
                e -> assertThat(e.code()).isEqualTo("NOTHING_DUE"));
    }

    @Test
    void badCountIs400AndAnUnknownUserIsRefused() {
        for (int count : new int[]{0, 21, -1}) {
            assertThatThrownBy(() -> service.start("ada", count)).isInstanceOfSatisfying(PracticeException.class,
                    e -> assertThat(e.status()).isEqualTo(400));
        }
        assertThatThrownBy(() -> service.start("nobody", 5)).isInstanceOf(UnknownUserException.class);
    }

    @Test
    void theStartLimitIsOwnedByReviewAndAnswersAreCheckedLikePractice() {
        ReviewSessionService limited = new ReviewSessionService(items, attempts, users, scheduler, clock, 1);
        due(1);
        limited.start("ada", 1);

        assertThatThrownBy(() -> limited.start("ada", 1)).isInstanceOfSatisfying(PracticeException.class,
                e -> assertThat(e.status()).isEqualTo(429));
    }

    @Test
    void theAnswerReturnsTheKeyOnceMovesTheScheduleOnceAndARepeatGetsTheFirstResult() {
        due(1);
        due(2);
        QuizSession session = service.start("ada", 2).session();
        int right = session.item(1).correctIndex();
        int wrong = (right + 1) % 4;

        QuizView.ReviewAnswerResult first = service.answer(session, "ada", session.id(), 1, wrong);
        QuizView.ReviewAnswerResult repeat = service.answer(session, "ada", session.id(), 1, right);

        assertThat(first.correct()).isFalse();
        assertThat(first.correctOptionIndex()).isEqualTo(right);
        assertThat(first.explanation()).isEqualTo("Why 1");
        assertThat(first.answeredCount()).isEqualTo(1);
        assertThat(first.totalCount()).isEqualTo(2);
        assertThat(first.box()).isEqualTo(2);
        assertThat(first.nextDueAt()).isEqualTo(NOW.plusSeconds(3 * 86400));
        assertThat(repeat).isEqualTo(first);
        verify(scheduler, times(1)).afterReviewAnswer(1L, 1L, false);
        assertThat(service.answer(session, "ada", session.id(), 2, session.item(2).correctIndex()).answeredCount())
                .isEqualTo(2);
        verify(scheduler).afterReviewAnswer(1L, 2L, true);
    }

    @Test
    void aReplacedWrongUserOrPracticeSessionIs409AndABadNumberOrIndexIs400() {
        due(1);
        QuizSession session = service.start("ada", 1).session();

        assertThatThrownBy(() -> service.answer(null, "ada", "x", 1, 0)).isInstanceOfSatisfying(PracticeException.class,
                e -> assertThat(e.getMessage()).isEqualTo("This review session was replaced. Start a new one."));
        assertThatThrownBy(() -> service.answer(session, "ada", "other", 1, 0)).isInstanceOf(PracticeException.class)
                .extracting(e -> ((PracticeException) e).status()).isEqualTo(409);
        assertThatThrownBy(() -> service.answer(session, "eve", session.id(), 1, 0)).isInstanceOf(PracticeException.class)
                .extracting(e -> ((PracticeException) e).status()).isEqualTo(409);
        QuizSession practice = new QuizSession("p", "ada", QuizSession.PRACTICE, "MID",
                List.of(new QuizSession.Item(1, 5L, 0, "e", 4)));
        assertThatThrownBy(() -> service.answer(practice, "ada", "p", 1, 0)).isInstanceOf(PracticeException.class)
                .extracting(e -> ((PracticeException) e).status()).isEqualTo(409);
        for (Object[] bad : new Object[][]{{2, 0}, {0, 0}, {1, 4}, {1, -1}, {null, 0}, {1, null}}) {
            assertThatThrownBy(() -> service.answer(session, "ada", session.id(), (Integer) bad[0], (Integer) bad[1]))
                    .isInstanceOfSatisfying(PracticeException.class, e -> assertThat(e.status()).isEqualTo(400));
        }
        verify(scheduler, never()).afterReviewAnswer(anyLong(), anyLong(), anyBoolean());
    }

    @Test
    void parallelAnswersToTheSameQuestionMoveTheScheduleOnceAndAgree() throws Exception {
        due(1);
        QuizSession session = service.start("ada", 1).session();
        int threads = 8;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<QuizView.ReviewAnswerResult> results = Collections.synchronizedList(new ArrayList<>());
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                int chosen = t % 4;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    results.add(service.answer(session, "ada", session.id(), 1, chosen));
                    return null;
                }));
            }
            ready.await();
            go.countDown();
            for (Future<?> f : futures) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(results).hasSize(threads).allSatisfy(r -> assertThat(r).isEqualTo(results.getFirst()));
        verify(scheduler, times(1)).afterReviewAnswer(eq(1L), eq(1L), anyBoolean());
    }
}
