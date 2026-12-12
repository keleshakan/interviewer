package interviewer.inw.assessment;

import interviewer.inw.assessment.AssessmentController.AdvanceRequest;
import interviewer.inw.assessment.AssessmentController.AdvanceResult;
import interviewer.inw.assessment.AssessmentController.AssessmentView;
import interviewer.inw.assessment.AssessmentController.FocusRequest;
import interviewer.inw.assessment.AssessmentController.StoredAssessment;
import interviewer.inw.assessment.AssessmentController.SubmissionRequest;
import interviewer.inw.assessment.AssessmentController.SubmissionResult;
import interviewer.inw.assessment.GeneratedAssessment.ClassicQuestion;
import interviewer.inw.assessment.GeneratedAssessment.CodingQuestion;
import interviewer.inw.assessment.GeneratedAssessment.MultipleChoiceQuestion;
import interviewer.inw.grading.GradingService;
import interviewer.inw.learning.FocusLoss;
import interviewer.inw.learning.LearningService;
import interviewer.inw.learning.SectionSeconds;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpSession;

import java.security.Principal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Per-section time limits: a mid-level assessment has 10 min multiple choice, 15 min coding, 5 min classic. */
class AssessmentControllerTest {

    private static final Instant START = Instant.parse("2026-12-11T10:00:00Z");
    private static final Principal USER = () -> "alice";

    private static final GeneratedAssessment ASSESSMENT = new GeneratedAssessment(
            List.of(question(0), question(1), question(2)),
            new CodingQuestion("Sum", null, "Print a + b.", "1 2", "3", "small", "// starter", "solution", List.of()),
            new ClassicQuestion(ClassicKind.ARCHITECTURE, null, "Explain a trade-off."));

    private final MutableClock clock = new MutableClock(START);
    private final AssessmentGenerator generator = mock(AssessmentGenerator.class);
    private final LearningService learningService = mock(LearningService.class);
    private final GradingService gradingService = mock(GradingService.class);
    private final AssessmentController controller =
            new AssessmentController(generator, learningService, gradingService, clock, new TimeLimits(1.0));
    private final MockHttpSession session = new MockHttpSession();

    private String assessmentId;

    @BeforeEach
    void startMidLevelAssessment() {
        when(generator.generate(Seniority.MID)).thenAnswer(invocation -> {
            // Generating takes a while; the clock must start only once it's done.
            clock.advance(Duration.ofMinutes(3));
            return ASSESSMENT;
        });
        when(learningService.record(any(), any(), anyList(), any(), any(), any(), any())).thenReturn(42L);

        AssessmentView view = body(controller.create("mid", session));
        assessmentId = view.id();
        assertThat(view.timing().section()).isEqualTo("mc");
        assertThat(view.timing().deadline()).isEqualTo(START.plus(Duration.ofMinutes(3 + 10)).toEpochMilli());
        assertThat(view.timing().serverNow()).isEqualTo(START.plus(Duration.ofMinutes(3)).toEpochMilli());
        assertThat(view.timing().limits()).isEqualTo(new SectionSeconds(10 * 60, 15 * 60, 5 * 60));
    }

    @Test
    void advancingInTimeLocksTheAnswersAndStartsTheNextClock() {
        clock.advance(Duration.ofMinutes(5));

        AdvanceResult result = body(controller.advance(mc(Arrays.asList(1, 2)), session));

        assertThat(result.late()).isFalse();
        assertThat(result.timing().section()).isEqualTo("coding");
        assertThat(result.timing().deadline()).isEqualTo(clock.instant().plus(Duration.ofMinutes(15)).toEpochMilli());
        StoredAssessment stored = stored();
        // Missing answers are padded as unanswered.
        assertThat(stored.multipleChoiceAnswers()).containsExactly(1, 2, null);
        assertThat(stored.timeUsed().multipleChoice()).isEqualTo(5 * 60);
    }

    @Test
    void answersWithinTheGracePeriodCountButTheTimeUsedIsCappedAtTheLimit() {
        clock.advance(Duration.ofMinutes(10).plusSeconds(30));

        AdvanceResult result = body(controller.advance(mc(List.of(0, 0, 0)), session));

        assertThat(result.late()).isFalse();
        assertThat(stored().multipleChoiceAnswers()).containsExactly(0, 0, 0);
        assertThat(stored().timeUsed().multipleChoice()).isEqualTo(10 * 60);
    }

    @Test
    void answersAfterTheGracePeriodAreNotCounted() {
        clock.advance(Duration.ofMinutes(10).plus(AssessmentController.GRACE).plusSeconds(1));

        AdvanceResult result = body(controller.advance(mc(List.of(0, 1, 2)), session));

        assertThat(result.late()).isTrue();
        assertThat(result.timing().section()).isEqualTo("coding");
        assertThat(stored().multipleChoiceAnswers()).containsExactly(null, null, null);
        assertThat(stored().timeUsed().multipleChoice()).isEqualTo(10 * 60);
    }

    @Test
    void aCheckInReturnsTheCurrentClockWithoutChangingAnything() {
        body(controller.advance(mc(List.of(0, 1, 2)), session));
        Instant codingStarted = clock.instant();
        StoredAssessment before = stored();
        clock.advance(Duration.ofMinutes(12));

        AssessmentController.TimingView timing = body(controller.timing(assessmentId, session));

        assertThat(timing.section()).isEqualTo("coding");
        assertThat(timing.deadline()).isEqualTo(codingStarted.plus(Duration.ofMinutes(15)).toEpochMilli());
        assertThat(timing.serverNow()).isEqualTo(clock.instant().toEpochMilli());
        assertThat(stored()).isEqualTo(before);
    }

    @Test
    void aCheckInForAReplacedAssessmentIsRejected() {
        assertThat(controller.timing("an-older-id", session).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(controller.timing(assessmentId, new MockHttpSession()).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void aFinishedSectionCannotBeSentAgain() {
        body(controller.advance(mc(List.of(0, 1, 2)), session));

        ResponseEntity<?> again = controller.advance(mc(List.of(1, 1, 1)), session);

        assertThat(again.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(stored().multipleChoiceAnswers()).containsExactly(0, 1, 2);
    }

    @Test
    void anotherSectionThanTheCurrentOneIsRejected() {
        ResponseEntity<?> response = controller.advance(
                new AdvanceRequest(assessmentId, "coding", null, "code"), session);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(stored().section()).isEqualTo(Section.MULTIPLE_CHOICE);
    }

    @Test
    void aReplacedAssessmentIsRejected() {
        ResponseEntity<?> response = controller.advance(
                new AdvanceRequest("an-older-id", "mc", List.of(0, 1, 2), null), session);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void theClassicSectionEndsOnlyBySubmitting() {
        body(controller.advance(mc(List.of(0, 1, 2)), session));
        body(controller.advance(coding("code"), session));

        ResponseEntity<?> response = controller.advance(
                new AdvanceRequest(assessmentId, "classic", null, null), session);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void submittingBeforeTheClassicSectionIsRejected() {
        ResponseEntity<?> response = controller.submit(new SubmissionRequest(assessmentId, "text"), session, USER);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        verify(learningService, never()).record(any(), any(), anyList(), any(), any(), any(), any());
    }

    @Test
    void aFullRunGradesTheLockedAnswersAndRecordsTheTimeUsed() {
        clock.advance(Duration.ofMinutes(8));
        body(controller.advance(mc(List.of(0, 0, 2)), session));
        clock.advance(Duration.ofMinutes(16)); // over the 15-minute limit, within the grace period
        body(controller.advance(coding("my code"), session));
        clock.advance(Duration.ofMinutes(4));

        SubmissionResult result = body(controller.submit(new SubmissionRequest(assessmentId, "my text"), session, USER));

        // Question i has correct option i: answers 0, 0, 2 get questions 1 and 3 right.
        assertThat(result.correctCount()).isEqualTo(2);
        assertThat(result.late()).isFalse();
        SectionSeconds expected = new SectionSeconds(8 * 60, 15 * 60, 4 * 60);
        assertThat(result.timeUsed()).isEqualTo(expected);
        assertThat(result.limits()).isEqualTo(new SectionSeconds(10 * 60, 15 * 60, 5 * 60));
        assertThat(result.focusLoss()).isEqualTo(FocusLoss.NONE);
        verify(learningService).record(eq("alice"), eq(Seniority.MID), anyList(), eq("my code"), eq("my text"),
                eq(expected), eq(FocusLoss.NONE));
        verify(gradingService).gradeInBackground(42L, ASSESSMENT);
        assertThat(session.getAttribute("currentAssessment")).isNull();
    }

    @Test
    void aLateClassicAnswerIsNotCounted() {
        body(controller.advance(mc(List.of(0, 1, 2)), session));
        body(controller.advance(coding("my code"), session));
        clock.advance(Duration.ofMinutes(5).plus(AssessmentController.GRACE).plusSeconds(1));

        SubmissionResult result = body(controller.submit(new SubmissionRequest(assessmentId, "my text"), session, USER));

        assertThat(result.late()).isTrue();
        assertThat(result.timeUsed().classic()).isEqualTo(5 * 60);
        verify(learningService).record(eq("alice"), eq(Seniority.MID), anyList(), eq("my code"), eq(""), any(), any());
    }

    @Test
    void aScaledDownAssessmentKeepsItsShortLimitsThroughEverySection() {
        AssessmentController testPhase =
                new AssessmentController(generator, learningService, gradingService, clock, new TimeLimits(0.5));
        MockHttpSession testSession = new MockHttpSession();
        AssessmentView view = body(testPhase.create("mid", testSession));
        Instant started = clock.instant();

        // At 50%: 10 min -> 5, 15 min -> 8 (7.5 rounded), 5 min -> 3 (2.5 rounded).
        assertThat(view.timing().limits()).isEqualTo(new SectionSeconds(5 * 60, 8 * 60, 3 * 60));
        assertThat(view.timing().deadline()).isEqualTo(started.plus(Duration.ofMinutes(5)).toEpochMilli());

        clock.advance(Duration.ofMinutes(6)); // over the 5-minute limit, within the grace period
        AdvanceResult result = body(testPhase.advance(
                new AdvanceRequest(view.id(), "mc", List.of(0, 1, 2), null), testSession));

        assertThat(result.late()).isFalse();
        assertThat(result.timing().deadline()).isEqualTo(clock.instant().plus(Duration.ofMinutes(8)).toEpochMilli());
        StoredAssessment stored = (StoredAssessment) testSession.getAttribute("currentAssessment");
        assertThat(stored.timeUsed().multipleChoice()).isEqualTo(5 * 60);
    }

    @Test
    void theTimeLimitsOfEveryLevelAreListed() {
        assertThat(controller.timeLimits()).containsOnlyKeys("junior", "mid", "senior")
                .containsEntry("senior", new SectionSeconds(10 * 60, 15 * 60, 5 * 60));
    }

    @Test
    void theCodingGuidanceAsksForAProblemThatFitsTheCodingTime() {
        for (Seniority level : Seniority.values()) {
            assertThat(level.guidance())
                    .contains("problem for about " + level.codingTime().toMinutes() + " minutes")
                    .doesNotContain("%d");
        }
    }

    @Test
    void leavingThePageIsCountedAndTheTimeAwayMeasuredByTheServer() {
        focus("left");
        clock.advance(Duration.ofSeconds(30));
        focus("back");

        SubmissionResult result = finish();

        assertThat(result.focusLoss()).isEqualTo(new FocusLoss(1, 30));
        verify(learningService).record(eq("alice"), eq(Seniority.MID), anyList(), any(), any(), any(),
                eq(new FocusLoss(1, 30)));
        assertThat(session.getAttribute("assessmentFocus")).isNull();
    }

    @Test
    void aRepeatedLeaveCountsOnceAndABackWithoutALeaveChangesNothing() {
        focus("back");
        focus("left");
        clock.advance(Duration.ofSeconds(10));
        focus("left"); // a tab switch fires both blur and visibilitychange
        clock.advance(Duration.ofSeconds(10));
        focus("back");
        focus("back");

        assertThat(finish().focusLoss()).isEqualTo(new FocusLoss(1, 20));
    }

    @Test
    void leavesAcrossSectionsAddUpAndAnOpenAbsenceCountsUntilSubmitting() {
        focus("left");
        clock.advance(Duration.ofSeconds(5));
        focus("back");
        body(controller.advance(mc(List.of(0, 1, 2)), session));
        body(controller.advance(coding("code"), session));
        focus("left");
        clock.advance(Duration.ofSeconds(40));

        SubmissionResult result = body(controller.submit(new SubmissionRequest(assessmentId, "text"), session, USER));

        assertThat(result.focusLoss()).isEqualTo(new FocusLoss(2, 45));
    }

    @Test
    void aFocusReportForAnotherAssessmentOrAnUnknownStateIsRejected() {
        assertThat(controller.focus(new FocusRequest("an-older-id", "left"), session).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
        assertThat(controller.focus(new FocusRequest(assessmentId, "left"), new MockHttpSession()).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
        assertThat(controller.focus(new FocusRequest(assessmentId, "gone"), session).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(finish().focusLoss()).isEqualTo(FocusLoss.NONE);
    }

    @Test
    void aNewAssessmentStartsWithoutTheLeavesOfTheOldOne() {
        focus("left");
        body(controller.create("mid", session));

        assertThat(session.getAttribute("assessmentFocus")).isNull();
    }

    private void focus(String state) {
        assertThat(controller.focus(new FocusRequest(assessmentId, state), session).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
    }

    /** Takes the remaining sections at once and submits. */
    private SubmissionResult finish() {
        body(controller.advance(mc(List.of(0, 1, 2)), session));
        body(controller.advance(coding("code"), session));
        return body(controller.submit(new SubmissionRequest(assessmentId, "text"), session, USER));
    }

    private AdvanceRequest mc(List<Integer> answers) {
        return new AdvanceRequest(assessmentId, "mc", answers, null);
    }

    private AdvanceRequest coding(String code) {
        return new AdvanceRequest(assessmentId, "coding", null, code);
    }

    private StoredAssessment stored() {
        return (StoredAssessment) session.getAttribute("currentAssessment");
    }

    @SuppressWarnings("unchecked")
    private static <T> T body(ResponseEntity<?> response) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return (T) response.getBody();
    }

    /** Question i has option i as its correct answer. */
    private static MultipleChoiceQuestion question(int correct) {
        return new MultipleChoiceQuestion("Topic " + correct, null, null, "Question " + correct,
                List.of("A", "B", "C", "D"), correct, "Because.");
    }

    /** A clock the test moves forward by hand. */
    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }
}
