package interviewer.inw.assessment;

import interviewer.inw.assessment.AssessmentController.AdvanceRequest;
import interviewer.inw.assessment.AssessmentController.AdvanceResult;
import interviewer.inw.assessment.AssessmentController.AssessmentView;
import interviewer.inw.assessment.AssessmentController.EndRequest;
import interviewer.inw.assessment.AssessmentController.FocusRequest;
import interviewer.inw.assessment.AssessmentController.StoredAssessment;
import interviewer.inw.assessment.AssessmentController.SubmissionRequest;
import interviewer.inw.assessment.AssessmentController.SubmissionResult;
import interviewer.inw.assessment.GeneratedAssessment.CodeReviewQuestion;
import interviewer.inw.assessment.GeneratedAssessment.DesignQuestion;
import interviewer.inw.assessment.GeneratedAssessment.MultipleChoiceQuestion;
import interviewer.inw.assessment.GeneratedAssessment.ReviewIssue;
import interviewer.inw.assessment.GeneratedAssessment.RubricItem;
import interviewer.inw.grading.GradingService;
import interviewer.inw.learning.FocusLoss;
import interviewer.inw.learning.LearningService;
import interviewer.inw.learning.SectionSeconds;
import interviewer.inw.user.UserService;
import interviewer.inw.user.UserSettings;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpSession;

import java.security.Principal;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Per-section time limits: a mid-level assessment has 20 min each for multiple choice, code review and design. */
class AssessmentControllerTest {

    private static final Instant START = Instant.parse("2026-12-11T10:00:00Z");
    private static final Principal USER = () -> "alice";

    private static final GeneratedAssessment ASSESSMENT = new GeneratedAssessment(
            List.of(question(0), question(1), question(2)),
            new CodeReviewQuestion("Spring", "Order lookup", "A service that finds orders.",
                    "class OrderService {\n    List<Order> find(String name) { return null; }\n}",
                    List.of(new ReviewIssue("SECURITY", "find", "PLANTED_ISSUE_MARKER", "FIX_MARKER"))),
            new DesignQuestion("Architecture", "URL shortener", "Design a URL shortener.",
                    List.of("Short links", "Many reads"), List.of(new RubricItem("RUBRIC_MARKER", 2))));

    private final MutableClock clock = new MutableClock(START);
    private final GenerationJobs generationJobs = mock(GenerationJobs.class);
    private final LearningService learningService = mock(LearningService.class);
    private final GradingService gradingService = mock(GradingService.class);
    private final UserService userService = mock(UserService.class);
    private final AssessmentController controller =
            new AssessmentController(generationJobs, learningService, gradingService, clock, new TimeLimits(1.0),
                    userService);
    private final MockHttpSession session = new MockHttpSession();

    private String assessmentId;

    @BeforeEach
    void startMidLevelAssessment() {
        when(learningService.record(any(), any(), anyList(), any(), any(), any(), any(), any(), any())).thenReturn(42L);
        when(userService.settings("alice")).thenReturn(new UserSettings(true));

        AssessmentView view = controller.begin(session, Seniority.MID, ASSESSMENT);
        assessmentId = view.id();
        assertThat(view.timing().section()).isEqualTo("mc");
        assertThat(view.timing().deadline()).isEqualTo(START.plus(Duration.ofMinutes(20)).toEpochMilli());
        assertThat(view.timing().serverNow()).isEqualTo(START.toEpochMilli());
        assertThat(view.timing().limits()).isEqualTo(new SectionSeconds(20 * 60, 20 * 60, 20 * 60));
    }

    @Test
    void startingWithoutAPreparedAssessmentIsNotFound() {
        MockHttpSession fresh = new MockHttpSession();
        when(generationJobs.find(any())).thenReturn(Optional.empty());

        assertThat(controller.start(fresh, USER).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        fresh.setAttribute(GenerationController.SESSION_KEY, "expired-job");
        assertThat(controller.start(fresh, USER).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(fresh.getAttribute(GenerationController.SESSION_KEY)).isNull();
    }

    @Test
    void startingWhileTheJobStillRunsIsAConflictAndKeepsTheCurrentAssessment() {
        GenerationJob job = new GenerationJob("job-1", Seniority.SENIOR, GenerationJob.Source.GENERATED, START);
        job.begin(START);
        session.setAttribute(GenerationController.SESSION_KEY, "job-1");
        when(generationJobs.find("job-1")).thenReturn(Optional.of(job));
        when(generationJobs.claim("job-1")).thenReturn(Optional.empty());

        ResponseEntity<?> response = controller.start(session, USER);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody()).isEqualTo(Map.of("message", "The assessment is not ready yet."));
        assertThat(stored().id()).isEqualTo(assessmentId);
        assertThat(session.getAttribute(GenerationController.SESSION_KEY)).isEqualTo("job-1");
    }

    @Test
    void startingAFailedOrCancelledJobExplainsWhy() {
        GenerationJob failed = new GenerationJob("failed", Seniority.MID, GenerationJob.Source.GENERATED, START);
        failed.begin(START);
        failed.fail("The model returned an incomplete assessment. Please try again.", START);
        GenerationJob cancelled = new GenerationJob("cancelled", Seniority.MID, GenerationJob.Source.GENERATED, START);
        cancelled.cancel(START);
        when(generationJobs.find("failed")).thenReturn(Optional.of(failed));
        when(generationJobs.find("cancelled")).thenReturn(Optional.of(cancelled));
        when(generationJobs.claim(any())).thenReturn(Optional.empty());

        session.setAttribute(GenerationController.SESSION_KEY, "failed");
        ResponseEntity<?> failure = controller.start(session, USER);
        assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(failure.getBody())
                .isEqualTo(Map.of("message", "The model returned an incomplete assessment. Please try again."));
        session.setAttribute(GenerationController.SESSION_KEY, "cancelled");
        ResponseEntity<?> cancel = controller.start(session, USER);
        assertThat(cancel.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(cancel.getBody()).isEqualTo(Map.of("message", "Preparing the assessment was cancelled."));
    }

    @Test
    void startingAPreparedAssessmentStartsTheClockWhenItIsClaimedNotWhenItWasGenerated() {
        // Generated at START, but the candidate only comes back 7 minutes later.
        GenerationJob job = new GenerationJob("job-2", Seniority.MID, GenerationJob.Source.GENERATED, START);
        job.begin(START);
        job.succeed(ASSESSMENT, START);
        clock.advance(Duration.ofMinutes(7));
        focus("left");
        session.setAttribute(GenerationController.SESSION_KEY, "job-2");
        when(generationJobs.find("job-2")).thenReturn(Optional.of(job));
        when(generationJobs.claim("job-2")).thenReturn(Optional.of(ASSESSMENT));

        AssessmentView view = body(controller.start(session, USER));

        Instant claimed = START.plus(Duration.ofMinutes(7));
        assertThat(view.id()).isNotEqualTo(assessmentId);
        assertThat(view.level()).isEqualTo("mid");
        assertThat(view.multipleChoiceQuestions()).hasSize(3);
        assertThat(view.timing().serverNow()).isEqualTo(claimed.toEpochMilli());
        assertThat(view.timing().deadline()).isEqualTo(claimed.plus(Duration.ofMinutes(20)).toEpochMilli());
        assertThat(stored().id()).isEqualTo(view.id());
        assertThat(stored().sectionStartedAt()).isEqualTo(claimed);
        assertThat(session.getAttribute(GenerationController.SESSION_KEY)).isNull();
        assertThat(session.getAttribute("assessmentFocus")).as("the old assessment's leaves").isNull();
    }

    @Test
    void aUserWithoutTimeLimitsGetsAnAssessmentWithoutADeadline() {
        when(userService.settings("alice")).thenReturn(new UserSettings(false));
        GenerationJob job = new GenerationJob("job-3", Seniority.MID, GenerationJob.Source.GENERATED, START);
        job.begin(START);
        job.succeed(ASSESSMENT, START);
        session.setAttribute(GenerationController.SESSION_KEY, "job-3");
        when(generationJobs.find("job-3")).thenReturn(Optional.of(job));
        when(generationJobs.claim("job-3")).thenReturn(Optional.of(ASSESSMENT));

        AssessmentView view = body(controller.start(session, USER));

        assertThat(view.timing().section()).isEqualTo("mc");
        assertThat(view.timing().deadline()).isNull();
        assertThat(view.timing().limits()).isNull();
        assertThat(stored().timed()).isFalse();
    }

    @Test
    void anAssessmentWithoutTimeLimitsNeverRunsLateAndRecordsTheFullTimeUsed() {
        assessmentId = controller.begin(session, Seniority.MID, ASSESSMENT, false).id();

        clock.advance(Duration.ofHours(2));
        AdvanceResult first = body(controller.advance(mc(List.of(0, 1, 2)), session));
        assertThat(first.late()).isFalse();
        assertThat(first.timing().deadline()).isNull();
        clock.advance(Duration.ofMinutes(50));
        body(controller.advance(review("my review"), session));
        clock.advance(Duration.ofMinutes(45));
        AssessmentController.TimingView checkIn = body(controller.timing(assessmentId, session));
        assertThat(checkIn.deadline()).isNull();

        SubmissionResult result = body(controller.submit(
                new SubmissionRequest(assessmentId, "my design"), session, USER));

        assertThat(result.late()).isFalse();
        assertThat(result.correctCount()).isEqualTo(3);
        assertThat(result.limits()).isNull();
        SectionSeconds expected = new SectionSeconds(2 * 60 * 60, 50 * 60, 45 * 60);
        assertThat(result.timeUsed()).isEqualTo(expected);
        verify(learningService).record(eq("alice"), eq(Seniority.MID), anyList(), any(), eq("my review"), any(),
                eq("my design"), eq(expected), any());
    }

    @Test
    void advancingInTimeLocksTheAnswersAndStartsTheNextClock() {
        clock.advance(Duration.ofMinutes(5));

        AdvanceResult result = body(controller.advance(mc(Arrays.asList(1, 2)), session));

        assertThat(result.late()).isFalse();
        assertThat(result.timing().section()).isEqualTo("review");
        assertThat(result.timing().deadline()).isEqualTo(clock.instant().plus(Duration.ofMinutes(20)).toEpochMilli());
        StoredAssessment stored = stored();
        // Missing answers are padded as unanswered.
        assertThat(stored.multipleChoiceAnswers()).containsExactly(1, 2, null);
        assertThat(stored.timeUsed().multipleChoice()).isEqualTo(5 * 60);
    }

    @Test
    void answersWithinTheGracePeriodCountButTheTimeUsedIsCappedAtTheLimit() {
        clock.advance(Duration.ofMinutes(20).plusSeconds(30));

        AdvanceResult result = body(controller.advance(mc(List.of(0, 0, 0)), session));

        assertThat(result.late()).isFalse();
        assertThat(stored().multipleChoiceAnswers()).containsExactly(0, 0, 0);
        assertThat(stored().timeUsed().multipleChoice()).isEqualTo(20 * 60);
    }

    @Test
    void answersAfterTheGracePeriodAreNotCounted() {
        clock.advance(Duration.ofMinutes(20).plus(AssessmentController.GRACE).plusSeconds(1));

        AdvanceResult result = body(controller.advance(mc(List.of(0, 1, 2)), session));

        assertThat(result.late()).isTrue();
        assertThat(result.timing().section()).isEqualTo("review");
        assertThat(stored().multipleChoiceAnswers()).containsExactly(null, null, null);
        assertThat(stored().timeUsed().multipleChoice()).isEqualTo(20 * 60);
    }

    @Test
    void aCheckInReturnsTheCurrentClockWithoutChangingAnything() {
        body(controller.advance(mc(List.of(0, 1, 2)), session));
        Instant reviewStarted = clock.instant();
        StoredAssessment before = stored();
        clock.advance(Duration.ofMinutes(12));

        AssessmentController.TimingView timing = body(controller.timing(assessmentId, session));

        assertThat(timing.section()).isEqualTo("review");
        assertThat(timing.deadline()).isEqualTo(reviewStarted.plus(Duration.ofMinutes(20)).toEpochMilli());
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
                new AdvanceRequest(assessmentId, "review", null, "my review"), session);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(stored().section()).isEqualTo(Section.MULTIPLE_CHOICE);
    }

    @Test
    void anUnknownSectionIsABadRequestThatNamesIt() {
        ResponseEntity<?> response = controller.advance(
                new AdvanceRequest(assessmentId, "coding", null, null), session);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody()).isEqualTo(Map.of("message", "Unknown section: coding"));
        assertThat(stored().section()).isEqualTo(Section.MULTIPLE_CHOICE);
    }

    @Test
    void aReplacedAssessmentIsRejected() {
        ResponseEntity<?> response = controller.advance(
                new AdvanceRequest("an-older-id", "mc", List.of(0, 1, 2), null), session);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void theDesignSectionEndsOnlyBySubmitting() {
        body(controller.advance(mc(List.of(0, 1, 2)), session));
        AdvanceResult second = body(controller.advance(review("my review"), session));
        assertThat(second.timing().section()).isEqualTo("design");
        assertThat(second.timing().deadline()).isEqualTo(clock.instant().plus(Duration.ofMinutes(20)).toEpochMilli());

        ResponseEntity<?> response = controller.advance(
                new AdvanceRequest(assessmentId, "design", null, "my design"), session);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void submittingBeforeTheDesignSectionIsRejected() {
        ResponseEntity<?> response = controller.submit(new SubmissionRequest(assessmentId, "text"), session, USER);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        verify(learningService, never()).record(any(), any(), anyList(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void aFullRunGradesTheLockedAnswersAndRecordsTheTimeUsed() {
        clock.advance(Duration.ofMinutes(8));
        body(controller.advance(mc(List.of(0, 0, 2)), session));
        clock.advance(Duration.ofMinutes(21)); // over the 20-minute limit, within the grace period
        body(controller.advance(review("my review"), session));
        clock.advance(Duration.ofMinutes(4));

        SubmissionResult result = body(controller.submit(
                new SubmissionRequest(assessmentId, "my design"), session, USER));

        // Question i has correct option i: answers 0, 0, 2 get questions 1 and 3 right.
        assertThat(result.correctCount()).isEqualTo(2);
        assertThat(result.late()).isFalse();
        SectionSeconds expected = new SectionSeconds(8 * 60, 20 * 60, 4 * 60);
        assertThat(result.timeUsed()).isEqualTo(expected);
        assertThat(result.limits()).isEqualTo(new SectionSeconds(20 * 60, 20 * 60, 20 * 60));
        assertThat(result.focusLoss()).isEqualTo(FocusLoss.NONE);
        // 4 points per correct question; this test assessment has 3 questions, so 12 + 30 review + 30 design.
        assertThat(result.points()).isEqualTo(new AssessmentController.PointsView(8, 12, 30, 72));
        verify(learningService).record(eq("alice"), eq(Seniority.MID), anyList(), eq(ASSESSMENT.codeReview()),
                eq("my review"), eq(ASSESSMENT.design()), eq("my design"), eq(expected), eq(FocusLoss.NONE));
        verify(gradingService).gradeInBackground(42L, ASSESSMENT);
        assertThat(session.getAttribute("currentAssessment")).isNull();
    }

    @Test
    void aLateDesignAnswerIsNotCounted() {
        body(controller.advance(mc(List.of(0, 1, 2)), session));
        body(controller.advance(review("my review"), session));
        clock.advance(Duration.ofMinutes(20).plus(AssessmentController.GRACE).plusSeconds(1));

        SubmissionResult result = body(controller.submit(
                new SubmissionRequest(assessmentId, "my design"), session, USER));

        assertThat(result.late()).isTrue();
        assertThat(result.timeUsed().design()).isEqualTo(20 * 60);
        verify(learningService).record(eq("alice"), eq(Seniority.MID), anyList(), any(), eq("my review"), any(),
                eq(""), any(), any());
    }

    @Test
    void aScaledDownAssessmentKeepsItsShortLimitsThroughEverySection() {
        AssessmentController testPhase =
                new AssessmentController(generationJobs, learningService, gradingService, clock, new TimeLimits(0.5),
                        userService);
        MockHttpSession testSession = new MockHttpSession();
        AssessmentView view = testPhase.begin(testSession, Seniority.MID, ASSESSMENT);
        Instant started = clock.instant();

        // At 50%: 20 min -> 10.
        assertThat(view.timing().limits()).isEqualTo(new SectionSeconds(10 * 60, 10 * 60, 10 * 60));
        assertThat(view.timing().deadline()).isEqualTo(started.plus(Duration.ofMinutes(10)).toEpochMilli());

        clock.advance(Duration.ofMinutes(10).plusSeconds(30)); // over the 10-minute limit, within the grace period
        AdvanceResult result = body(testPhase.advance(
                new AdvanceRequest(view.id(), "mc", List.of(0, 1, 2), null), testSession));

        assertThat(result.late()).isFalse();
        assertThat(result.timing().deadline()).isEqualTo(clock.instant().plus(Duration.ofMinutes(10)).toEpochMilli());
        StoredAssessment stored = (StoredAssessment) testSession.getAttribute("currentAssessment");
        assertThat(stored.timeUsed().multipleChoice()).isEqualTo(10 * 60);
    }

    @Test
    void theCodeReviewAndDesignAreSentWithoutThePlantedIssuesOrTheRubric() {
        AssessmentView assessment = AssessmentView.from(assessmentId, Seniority.MID, ASSESSMENT, null);

        assertThat(assessment.codeReview().title()).isEqualTo("Order lookup");
        assertThat(assessment.codeReview().code()).startsWith("class OrderService {");
        assertThat(assessment.design().requirements()).containsExactly("Short links", "Many reads");
        // The issues and the rubric only leave the server after grading, through GET .../results/{id}/evaluation.
        String json = tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(assessment);
        assertThat(json).doesNotContain("PLANTED_ISSUE_MARKER", "FIX_MARKER", "RUBRIC_MARKER", "issues", "rubric");
    }

    @Test
    void theTimeLimitsOfEveryLevelAreListed() {
        assertThat(controller.timeLimits()).containsOnlyKeys("junior", "mid", "senior")
                .containsEntry("senior", new SectionSeconds(20 * 60, 20 * 60, 25 * 60));
    }

    @Test
    void theReviewAndDesignGuidanceAskForQuestionsThatFitTheirTime() {
        for (Seniority level : Seniority.values()) {
            assertThat(level.codeReviewGuidance())
                    .contains("for about " + level.codeReviewTime().toMinutes() + " minutes")
                    .contains("Plant " + level.codeReviewIssues())
                    .doesNotContain("%d");
            assertThat(level.designGuidance())
                    .contains("for about " + level.designTime().toMinutes() + " minutes")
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
        verify(learningService).record(eq("alice"), eq(Seniority.MID), anyList(), any(), any(), any(), any(), any(),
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
        body(controller.advance(review("my review"), session));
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
        controller.begin(session, Seniority.MID, ASSESSMENT);

        assertThat(session.getAttribute("assessmentFocus")).isNull();
    }

    @Test
    void oneLeaveOnlyWarnsAndTheAssessmentGoesOn() {
        focus("left");
        focus("back");

        assertThat(controller.end(endMc(List.of(0, 1, 2)), session, USER).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
        SubmissionResult result = finish();
        assertThat(result.endedByLeaving()).isFalse();
        assertThat(result.correctCount()).isEqualTo(3);
    }

    @Test
    void theSecondLeaveEndsTheAssessmentWithTheAnswersGivenSoFar() {
        clock.advance(Duration.ofMinutes(2));
        focus("left");
        focus("back");
        clock.advance(Duration.ofMinutes(3));
        focus("left");

        // The assessment is over: no next section.
        assertThat(controller.advance(mc(List.of(0, 1, 2)), session).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        SubmissionResult result = body(controller.end(endMc(Arrays.asList(0, null, 1)), session, USER));

        assertThat(result.endedByLeaving()).isTrue();
        assertThat(result.late()).isFalse();
        assertThat(result.correctCount()).isEqualTo(1);
        SectionSeconds expected = new SectionSeconds(5 * 60, 0, 0);
        assertThat(result.timeUsed()).isEqualTo(expected);
        assertThat(result.focusLoss().timesLeft()).isEqualTo(2);
        verify(learningService).record(eq("alice"), eq(Seniority.MID), anyList(), any(), eq(""), any(), eq(""),
                eq(expected), any());
        verify(gradingService).gradeInBackground(42L, ASSESSMENT);
        assertThat(session.getAttribute("currentAssessment")).isNull();
        assertThat(session.getAttribute("assessmentFocus")).isNull();
    }

    @Test
    void endingInTheCodeReviewKeepsTheEarlierAnswersAndTakesTheCurrentReview() {
        body(controller.advance(mc(List.of(0, 1, 2)), session));
        focus("left");
        focus("back");
        clock.advance(Duration.ofMinutes(6));
        focus("left");

        SubmissionResult result = body(controller.end(
                new EndRequest(assessmentId, "review", null, "half done", null), session, USER));

        assertThat(result.endedByLeaving()).isTrue();
        assertThat(result.correctCount()).isEqualTo(3);
        verify(learningService).record(eq("alice"), eq(Seniority.MID), anyList(), any(), eq("half done"), any(),
                eq(""), eq(new SectionSeconds(0, 6 * 60, 0)), any());
    }

    @Test
    void endingInTheLastSectionTakesTheDesignAnswer() {
        body(controller.advance(mc(List.of(0, 1, 2)), session));
        body(controller.advance(review("my review"), session));
        focus("left");
        focus("back");
        focus("left");

        SubmissionResult result = body(controller.end(
                new EndRequest(assessmentId, "design", null, null, "my design"), session, USER));

        assertThat(result.endedByLeaving()).isTrue();
        verify(learningService).record(eq("alice"), eq(Seniority.MID), anyList(), any(), eq("my review"), any(),
                eq("my design"), any(), any());
    }

    @Test
    void answersSentLongAfterTheSecondLeaveAreNotCounted() {
        focus("left");
        focus("back");
        focus("left");
        clock.advance(AssessmentController.GRACE.plusSeconds(1));

        SubmissionResult result = body(controller.end(endMc(List.of(0, 1, 2)), session, USER));

        assertThat(result.late()).isTrue();
        assertThat(result.correctCount()).isZero();
        assertThat(result.endedByLeaving()).isTrue();
    }

    private void focus(String state) {
        assertThat(controller.focus(new FocusRequest(assessmentId, state), session).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
    }

    /** Takes the remaining sections at once and submits. */
    private SubmissionResult finish() {
        body(controller.advance(mc(List.of(0, 1, 2)), session));
        body(controller.advance(review("my review"), session));
        return body(controller.submit(new SubmissionRequest(assessmentId, "my design"), session, USER));
    }

    private AdvanceRequest mc(List<Integer> answers) {
        return new AdvanceRequest(assessmentId, "mc", answers, null);
    }

    private EndRequest endMc(List<Integer> answers) {
        return new EndRequest(assessmentId, "mc", answers, null, null);
    }

    private AdvanceRequest review(String text) {
        return new AdvanceRequest(assessmentId, "review", null, text);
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
}
