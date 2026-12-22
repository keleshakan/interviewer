package interviewer.inw.learning;

import interviewer.inw.assessment.Seniority;
import interviewer.inw.user.User;
import interviewer.inw.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The table, its unique key and the queries on H2 in PostgreSQL mode. */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:review-db;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect"
})
@Import(MutableClockConfig.class)
class ReviewItemDbTest {

    private static final String OPTIONS = "[\"a\",\"b\",\"c\",\"d\"]";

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

    private User ada;

    @BeforeEach
    void seed() {
        items.deleteAll();
        results.deleteAll();
        users.deleteAll();
        clock.set(Instant.parse("2026-12-22T10:00:00Z"));
        ada = users.save(new User("ada", "x"));
    }

    private AssessmentResult submit(String question, boolean correct) {
        AssessmentResult result = new AssessmentResult(ada, Seniority.MID, 0, 1, clock.instant());
        result.addAttempt(new QuestionAttempt(1, "Collections", null, null, question, "a", "b", correct, "why", OPTIONS));
        results.saveAndFlush(result);
        scheduler.afterRecord(ada, result);
        items.flush();
        return result;
    }

    @Test
    void theSameQuestionTwiceIsOneItemAndTheDatabaseRefusesADuplicate() {
        AssessmentResult first = submit("Q1?", false);
        clock.advance(Duration.ofDays(1));
        AssessmentResult second = submit("  q1?", false);

        assertThat(items.findAll()).hasSize(1);
        ReviewItem item = items.findAll().getFirst();
        assertThat(item.getTimesWrong()).isEqualTo(2);
        assertThat(item.getAttemptId()).isEqualTo(second.getAttempts().getFirst().getId())
                .isNotEqualTo(first.getAttempts().getFirst().getId());
        assertThatThrownBy(() -> items.saveAndFlush(new ReviewItem(ada, item.getContentHash(), 1L, clock.instant())))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void correctWithoutAnItemCreatesNothingAndACorrectRepeatAdvances() {
        submit("Q1?", true);
        assertThat(items.count()).isZero();
        submit("Q1?", false);
        clock.advance(Duration.ofDays(1));

        submit("Q1?", true);

        assertThat(items.findAll().getFirst().getLeitnerBox()).isEqualTo(2);
    }

    @Test
    void dueQueryIsOldestFirstCappedAndPerUser() {
        submit("Q1?", false);
        clock.advance(Duration.ofHours(1));
        submit("Q2?", false);
        clock.advance(Duration.ofHours(1));
        submit("Q3?", false);
        clock.advance(Duration.ofDays(2));

        var page = items.findDue(ada.getId(), clock.instant(), org.springframework.data.domain.PageRequest.of(0, 2));

        assertThat(page).hasSize(2);
        assertThat(page.get(0).getDueAt()).isBefore(page.get(1).getDueAt());
        assertThat(items.findDue(ada.getId() + 999, clock.instant(), org.springframework.data.domain.PageRequest.of(0, 5)))
                .isEmpty();
        assertThat(items.countByUserIdAndDueAtLessThanEqual(ada.getId(), clock.instant())).isEqualTo(3);
    }

    @Test
    void recordCreatesItemsThroughTheService() {
        // A smoke check of the real wiring: LearningService.record -> ReviewScheduler -> database.
        var question = new interviewer.inw.assessment.GeneratedAssessment.MultipleChoiceQuestion("Collections", null,
                null, "Wired?", java.util.List.of("a", "b", "c", "d"), 1, "why");
        learning.record("ada", Seniority.MID, java.util.List.of(new GradedQuestion(question, 0, false)), null, null,
                null, "d", new SectionSeconds(1, 2, 3), FocusLoss.NONE);

        assertThat(items.findAll()).hasSize(1);
        assertThat(learning.reviewSummary("ada").totalCount()).isEqualTo(1);
        assertThat(learning.reviewSummary("ada").boxes()).containsExactly(1, 0, 0, 0, 0);
    }
}
