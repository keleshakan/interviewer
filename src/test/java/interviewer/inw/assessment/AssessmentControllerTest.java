package interviewer.inw.assessment;

import interviewer.inw.assessment.AssessmentController.AdvanceRequest;
import interviewer.inw.assessment.AssessmentController.AdvanceResult;
import interviewer.inw.assessment.AssessmentController.AssessmentView;
import interviewer.inw.assessment.AssessmentController.FocusRequest;
import interviewer.inw.assessment.AssessmentController.StoredAssessment;
import interviewer.inw.assessment.AssessmentController.SubmissionRequest;
import interviewer.inw.assessment.AssessmentController.SubmissionResult;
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

/** Per-section time limits: a mid-level assessment has 20 min multiple choice and 20 min per coding question. */
class AssessmentControllerTest {

    private static final Instant START = Instant.parse("2026-12-11T10:00:00Z");
    private static final Principal USER = () -> "alice";

    private static final GeneratedAssessment ASSESSMENT = new GeneratedAssessment(
            List.of(question(0), question(1), question(2)),
            List.of(new CodingQuestion("Sum", "Medium", "Return a + b.", List.of("a", "b"),
                            List.of(new GeneratedAssessment.Example("1\n2", "3")), "small", "// starter", "harness",
                            "solution", List.of()),
                    new CodingQuestion("Max", "Medium", "Return the largest number.", List.of("nums"),
                            List.of(new GeneratedAssessment.Example("[1,3,2]", "3")), "small", "// second starter",
                            "harness", "solution", List.of())));

    private final MutableClock clock = new MutableClock(START);
    private final GenerationJobs generationJobs = mock(GenerationJobs.class);
    private final LearningService learningService = mock(LearningService.class);
    private final GradingService gradingService = mock(GradingService.class);
    private final AssessmentController controller =
            new AssessmentController(generationJobs, learningService, gradingService, clock, new TimeLimits(1.0));
    private final MockHttpSession session = new MockHttpSession();

    private String assessmentId;

    @BeforeEach
    void startMidLevelAssessment() {
        when(learningService.record(any(), any(), anyList(), anyList(), anyList(), any(), any())).thenReturn(42L);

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

        assertThat(controller.start(fresh).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        fresh.setAttribute(GenerationController.SESSION_KEY, "expired-job");
        assertThat(controller.start(fresh).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(fresh.getAttribute(GenerationController.SESSION_KEY)).isNull();
    }

    @Test
    void startingWhileTheJobStillRunsIsAConflictAndKeepsTheCurrentAssessment() {
        GenerationJob job = new GenerationJob("job-1", Seniority.SENIOR, GenerationJob.Source.GENERATED, START);
        job.begin(START);
        session.setAttribute(GenerationController.SESSION_KEY, "job-1");
        when(generationJobs.find("job-1")).thenReturn(Optional.of(job));
        when(generationJobs.claim("job-1")).thenReturn(Optional.empty());

        ResponseEntity<?> response = controller.start(session);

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
        ResponseEntity<?> failure = controller.start(session);
        assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(failure.getBody())
                .isEqualTo(Map.of("message", "The model returned an incomplete assessment. Please try again."));
        session.setAttribute(GenerationController.SESSION_KEY, "cancelled");
        ResponseEntity<?> cancel = controller.start(session);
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

        AssessmentView view = body(controller.start(session));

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
    void advancingInTimeLocksTheAnswersAndStartsTheNextClock() {
        clock.advance(Duration.ofMinutes(5));

        AdvanceResult result = body(controller.advance(mc(Arrays.asList(1, 2)), session));

        assertThat(result.late()).isFalse();
        assertThat(result.timing().section()).isEqualTo("coding");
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
        assertThat(result.timing().section()).isEqualTo("coding");
        assertThat(stored().multipleChoiceAnswers()).containsExactly(null, null, null);
        assertThat(stored().timeUsed().multipleChoice()).isEqualTo(20 * 60);
    }

    @Test
    void aCheckInReturnsTheCurrentClockWithoutChangingAnything() {
        body(controller.advance(mc(List.of(0, 1, 2)), session));
        Instant codingStarted = clock.instant();
        StoredAssessment before = stored();
        clock.advance(Duration.ofMinutes(12));

        AssessmentController.TimingView timing = body(controller.timing(assessmentId, session));

        assertThat(timing.section()).isEqualTo("coding");
        assertThat(timing.deadline()).isEqualTo(codingStarted.plus(Duration.ofMinutes(20)).toEpochMilli());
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
    void theSecondCodingSectionEndsOnlyBySubmitting() {
        body(controller.advance(mc(List.of(0, 1, 2)), session));
        AdvanceResult second = body(controller.advance(coding("code"), session));
        assertThat(second.timing().section()).isEqualTo("coding2");
        assertThat(second.timing().deadline()).isEqualTo(clock.instant().plus(Duration.ofMinutes(20)).toEpochMilli());

        ResponseEntity<?> response = controller.advance(
                new AdvanceRequest(assessmentId, "coding2", null, "more code"), session);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void submittingBeforeTheSecondCodingSectionIsRejected() {
        ResponseEntity<?> response = controller.submit(new SubmissionRequest(assessmentId, "text"), session, USER);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        verify(learningService, never()).record(any(), any(), anyList(), anyList(), anyList(), any(), any());
    }

    @Test
    void aFullRunGradesTheLockedAnswersAndRecordsTheTimeUsed() {
        clock.advance(Duration.ofMinutes(8));
        body(controller.advance(mc(List.of(0, 0, 2)), session));
        clock.advance(Duration.ofMinutes(21)); // over the 20-minute limit, within the grace period
        body(controller.advance(coding("my code"), session));
        clock.advance(Duration.ofMinutes(4));

        SubmissionResult result = body(controller.submit(
                new SubmissionRequest(assessmentId, "my second code"), session, USER));

        // Question i has correct option i: answers 0, 0, 2 get questions 1 and 3 right.
        assertThat(result.correctCount()).isEqualTo(2);
        assertThat(result.late()).isFalse();
        SectionSeconds expected = new SectionSeconds(8 * 60, 20 * 60, 4 * 60);
        assertThat(result.timeUsed()).isEqualTo(expected);
        assertThat(result.limits()).isEqualTo(new SectionSeconds(20 * 60, 20 * 60, 20 * 60));
        assertThat(result.focusLoss()).isEqualTo(FocusLoss.NONE);
        // 4 points per correct question; this test assessment has 3 questions, so 12 + 2 x 30 coding.
        assertThat(result.points()).isEqualTo(new AssessmentController.PointsView(8, 12, 30, 72));
        verify(learningService).record(eq("alice"), eq(Seniority.MID), anyList(),
                eq(List.of("my code", "my second code")),
                eq(ASSESSMENT.codingQuestions()), eq(expected), eq(FocusLoss.NONE));
        verify(gradingService).gradeInBackground(42L, ASSESSMENT);
        assertThat(session.getAttribute("currentAssessment")).isNull();
    }

    @Test
    void aLateSecondCodingAnswerIsNotCounted() {
        body(controller.advance(mc(List.of(0, 1, 2)), session));
        body(controller.advance(coding("my code"), session));
        clock.advance(Duration.ofMinutes(20).plus(AssessmentController.GRACE).plusSeconds(1));

        SubmissionResult result = body(controller.submit(
                new SubmissionRequest(assessmentId, "my second code"), session, USER));

        assertThat(result.late()).isTrue();
        assertThat(result.timeUsed().secondCoding()).isEqualTo(20 * 60);
        verify(learningService).record(eq("alice"), eq(Seniority.MID), anyList(), eq(List.of("my code", "")), anyList(),
                any(), any());
    }

    @Test
    void aScaledDownAssessmentKeepsItsShortLimitsThroughEverySection() {
        AssessmentController testPhase =
                new AssessmentController(generationJobs, learningService, gradingService, clock, new TimeLimits(0.5));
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
    void theCodingQuestionsAreSentWithoutTheirSecretsAndWithNamedExampleParameters() {
        AssessmentView assessment = AssessmentView.from(assessmentId, Seniority.MID, ASSESSMENT, null);
        assertThat(assessment.codingQuestions()).extracting(AssessmentController.CodingQuestionView::title)
                .containsExactly("Sum", "Max");
        AssessmentController.CodingQuestionView view = assessment.codingQuestions().getFirst();

        assertThat(view.difficulty()).isEqualTo("Medium");
        assertThat(view.examples()).containsExactly(new AssessmentController.ExampleView("a = 1, b = 2", "3"));
        assertThat(view.starterCode()).isEqualTo("// starter");
        // The reference solution only leaves the server after grading, through GET .../results/{id}/solutions.
        String json = tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(assessment);
        assertThat(json).doesNotContain("referenceSolution", "solution", "harness", "testCases");
        assertThat(AssessmentController.ExampleView.of(new GeneratedAssessment.Example("[1,2]", "3"),
                List.of("a", "b")).input()).as("lines and names do not match").isEqualTo("[1,2]");
    }

    @Test
    void theTimeLimitsOfEveryLevelAreListed() {
        assertThat(controller.timeLimits()).containsOnlyKeys("junior", "mid", "senior")
                .containsEntry("senior", new SectionSeconds(20 * 60, 20 * 60, 20 * 60));
    }

    @Test
    void theCodingGuidanceAsksForAProblemThatFitsTheCodingTime() {
        for (Seniority level : Seniority.values()) {
            assertThat(level.guidance())
                    .contains("problems, each for about " + level.codingTime().toMinutes() + " minutes")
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
        verify(learningService).record(eq("alice"), eq(Seniority.MID), anyList(), anyList(), anyList(), any(),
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
        controller.begin(session, Seniority.MID, ASSESSMENT);

        assertThat(session.getAttribute("assessmentFocus")).isNull();
    }

    @Test
    void oneLeaveOnlyWarnsAndTheAssessmentGoesOn() {
        focus("left");
        focus("back");

        assertThat(controller.end(mc(List.of(0, 1, 2)), session, USER).getStatusCode())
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
        SubmissionResult result = body(controller.end(mc(Arrays.asList(0, null, 1)), session, USER));

        assertThat(result.endedByLeaving()).isTrue();
        assertThat(result.late()).isFalse();
        assertThat(result.correctCount()).isEqualTo(1);
        SectionSeconds expected = new SectionSeconds(5 * 60, 0, 0);
        assertThat(result.timeUsed()).isEqualTo(expected);
        assertThat(result.focusLoss().timesLeft()).isEqualTo(2);
        verify(learningService).record(eq("alice"), eq(Seniority.MID), anyList(), eq(List.of("", "")), anyList(),
                eq(expected), any());
        verify(gradingService).gradeInBackground(42L, ASSESSMENT);
        assertThat(session.getAttribute("currentAssessment")).isNull();
        assertThat(session.getAttribute("assessmentFocus")).isNull();
    }

    @Test
    void endingInACodingSectionKeepsTheEarlierAnswersAndTakesTheCurrentCode() {
        body(controller.advance(mc(List.of(0, 1, 2)), session));
        focus("left");
        focus("back");
        clock.advance(Duration.ofMinutes(6));
        focus("left");

        SubmissionResult result = body(controller.end(coding("half done"), session, USER));

        assertThat(result.endedByLeaving()).isTrue();
        assertThat(result.correctCount()).isEqualTo(3);
        verify(learningService).record(eq("alice"), eq(Seniority.MID), anyList(), eq(List.of("half done", "")), anyList(),
                eq(new SectionSeconds(0, 6 * 60, 0)), any());
    }

    @Test
    void endingInTheLastSectionTakesTheSecondCodingAnswer() {
        body(controller.advance(mc(List.of(0, 1, 2)), session));
        body(controller.advance(coding("first"), session));
        focus("left");
        focus("back");
        focus("left");

        SubmissionResult result = body(controller.end(
                new AdvanceRequest(assessmentId, "coding2", null, "second"), session, USER));

        assertThat(result.endedByLeaving()).isTrue();
        verify(learningService).record(eq("alice"), eq(Seniority.MID), anyList(), eq(List.of("first", "second")), anyList(),
                any(), any());
    }

    @Test
    void answersSentLongAfterTheSecondLeaveAreNotCounted() {
        focus("left");
        focus("back");
        focus("left");
        clock.advance(AssessmentController.GRACE.plusSeconds(1));

        SubmissionResult result = body(controller.end(mc(List.of(0, 1, 2)), session, USER));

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
}
