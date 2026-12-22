package interviewer.inw.learning;

import interviewer.inw.assessment.GeneratedAssessment.MultipleChoiceQuestion;
import interviewer.inw.assessment.Seniority;
import interviewer.inw.user.User;
import interviewer.inw.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Step 2d against a real H2 database and the real Spring proxies: the after-commit hook of LearningService.record, the
 * version column on rows that pre-date it, a real optimistic-lock race and the persisted postpone. No model, no server.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:review-real;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect"
})
@Import(MutableClockConfig.class)
class ReviewRealDatabaseTest {

    private static final Instant T0 = Instant.parse("2026-12-22T10:00:00Z");

    @Autowired
    private UserRepository users;
    @Autowired
    private AssessmentResultRepository results;
    @Autowired
    private ReviewItemRepository items;
    @Autowired
    private ReviewScheduler scheduler;
    @Autowired
    private LearningService learning;
    @Autowired
    private MutableClock clock;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PlatformTransactionManager txManager;

    private User ada;

    @BeforeEach
    void seed() {
        items.deleteAll();
        results.deleteAll();
        users.deleteAll();
        clock.set(T0);
        ada = users.save(new User("ada", "x"));
    }

    private static MultipleChoiceQuestion question(String text) {
        return new MultipleChoiceQuestion("Collections", null, null, text, List.of("a", "b", "c", "d"), 1, "why");
    }

    @Test
    void submitThroughTheRealServiceCreatesItemsOnlyForWrongAndUnansweredQuestions() {
        learning.record("ada", Seniority.MID, List.of(
                new GradedQuestion(question("Wrong?"), 0, false),
                new GradedQuestion(question("Right?"), 1, true),
                new GradedQuestion(question("Skipped?"), null, false)),
                null, null, null, "d", new SectionSeconds(1, 2, 3), FocusLoss.NONE);

        List<ReviewItem> all = items.findAll();
        assertThat(all).hasSize(2);
        for (ReviewItem item : all) {
            assertThat(item.getLeitnerBox()).isEqualTo(1);
            assertThat(item.getDueAt()).isEqualTo(T0.plus(Duration.ofDays(1)));
            assertThat(item.getTimesWrong()).isEqualTo(1);
            assertThat(item.getTimesCorrect()).isZero();
        }
        assertThat(all).extracting(ReviewItem::getContentHash)
                .doesNotContain(QuestionFingerprint.of(null, null, "Right?"));
        ReviewSummary summary = learning.reviewSummary("ada");
        assertThat(summary.totalCount()).isEqualTo(2);
        assertThat(summary.dueCount()).as("due tomorrow").isZero();
        assertThat(summary.boxes()).containsExactly(2, 0, 0, 0, 0);
    }

    @Test
    void aRightAnswerLaterAdvancesTheExistingItemAndBox5StaysAt5WithThirtyDays() {
        learning.record("ada", Seniority.MID, List.of(new GradedQuestion(question("Q?"), 0, false)), null, null, null,
                "d", new SectionSeconds(1, 2, 3), FocusLoss.NONE);
        Instant now = T0;
        for (int i = 0; i < 6; i++) {
            now = now.plus(Duration.ofDays(40));
            clock.set(now);
            learning.record("ada", Seniority.MID, List.of(new GradedQuestion(question("Q?"), 1, true)), null, null,
                    null, "d", new SectionSeconds(1, 2, 3), FocusLoss.NONE);
        }
        ReviewItem item = items.findAll().getFirst();
        assertThat(item.getLeitnerBox()).isEqualTo(5);
        assertThat(item.getDueAt()).isEqualTo(now.plus(Duration.ofDays(30)));
        assertThat(items.count()).isEqualTo(1);
    }

    @Test
    void aRowInsertedWithoutTheVersionColumnGetsTheDefaultAndCanBeUpdatedThroughJpa() {
        jdbc.update("insert into review_items (user_id, content_hash, attempt_id, leitner_box, due_at, "
                        + "times_correct, times_wrong, created_at) values (?, ?, ?, ?, ?, ?, ?, ?)",
                ada.getId(), "legacyhash", 1L, 1, Timestamp.from(T0), 0, 1, Timestamp.from(T0));
        Long version = jdbc.queryForObject("select version from review_items where content_hash = 'legacyhash'",
                Long.class);
        assertThat(version).isNotNull().isZero();

        Long id = items.findAll().getFirst().getId();
        clock.advance(Duration.ofDays(1));
        Optional<Leitner.Step> step = scheduler.afterReviewAnswer(ada.getId(), id, true);

        assertThat(step).isPresent();
        assertThat(step.get().box()).isEqualTo(2);
        assertThat(jdbc.queryForObject("select version from review_items where id = ?", Long.class, id)).isEqualTo(1L);
    }

    @Test
    void aStaleWriterIsRefusedByTheVersionAndTheSchedulerReturnsTheCurrentState() throws Exception {
        ReviewItem seeded = items.saveAndFlush(new ReviewItem(ada, "hash", 1L, T0));
        Long id = seeded.getId();
        clock.advance(Duration.ofDays(1));

        // Plain proof that the version column really guards the row: a detached copy loses against a newer write.
        ReviewItem stale = items.findById(id).orElseThrow();
        scheduler.afterReviewAnswer(ada.getId(), id, true);
        assertThatThrownBy(() -> {
            stale.advance(clock.instant());
            items.saveAndFlush(stale);
        }).isInstanceOf(ObjectOptimisticLockingFailureException.class);

        // Then a real race: several threads answer the same due item at once. Nobody sees an error and the item
        // moves exactly one box in total (the due check turns the later writers into no-ops).
        items.deleteAll();
        Long raceId = items.saveAndFlush(new ReviewItem(ada, "race", 1L, clock.instant().minus(Duration.ofDays(2))))
                .getId();
        int threads = 6;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Optional<Leitner.Step>>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                Callable<Optional<Leitner.Step>> task = () -> {
                    ready.countDown();
                    go.await();
                    return scheduler.afterReviewAnswer(ada.getId(), raceId, true);
                };
                futures.add(pool.submit(task));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            for (Future<Optional<Leitner.Step>> future : futures) {
                Optional<Leitner.Step> step = future.get(30, TimeUnit.SECONDS);
                assertThat(step).isPresent();
                assertThat(step.get().box()).isEqualTo(2);
            }
        } finally {
            pool.shutdownNow();
        }
        ReviewItem after = items.findById(raceId).orElseThrow();
        assertThat(after.getLeitnerBox()).isEqualTo(2);
        assertThat(after.getTimesCorrect()).isEqualTo(1);
    }

    @Test
    void anOptimisticConflictInsideTheTransactionIsAbsorbed() {
        Long id = items.saveAndFlush(new ReviewItem(ada, "conflict", 1L, clock.instant().minus(Duration.ofDays(2))))
                .getId();
        // Another writer commits between this transaction's read and its flush.
        TransactionTemplate outer = new TransactionTemplate(txManager);
        Integer boxSeenByOuter = outer.execute(status -> {
            ReviewItem mine = items.findById(id).orElseThrow();
            jdbc.update("update review_items set version = version + 1, leitner_box = 3 where id = ?", id);
            assertThat(mine.getLeitnerBox()).isEqualTo(1);
            return mine.getLeitnerBox();
        });
        assertThat(boxSeenByOuter).isEqualTo(1);
        // The scheduler itself reads fresh inside its own transaction, so it sees box 3 and (still due) advances it.
        assertThat(scheduler.afterReviewAnswer(ada.getId(), id, true).orElseThrow().box()).isEqualTo(4);
    }

    @Test
    void postponeUnusableIsPersistedAndRemovesTheItemFromTheDueCount() {
        Long id = items.saveAndFlush(new ReviewItem(ada, "bad", 999L, T0)).getId();
        clock.advance(Duration.ofDays(2));
        assertThat(learning.reviewSummary("ada").dueCount()).isEqualTo(1);

        scheduler.postponeUnusable(ada.getId(), id);

        assertThat(learning.reviewSummary("ada").dueCount()).isZero();
        assertThat(items.findById(id).orElseThrow().getDueAt()).isEqualTo(clock.instant().plus(Duration.ofDays(365)));
        // Someone else's id changes nothing.
        User eve = users.save(new User("eve", "x"));
        Long other = items.saveAndFlush(new ReviewItem(ada, "other", 1L, T0)).getId();
        scheduler.postponeUnusable(eve.getId(), other);
        assertThat(items.findById(other).orElseThrow().getDueAt()).isEqualTo(T0.plus(Duration.ofDays(1)));
    }
}
