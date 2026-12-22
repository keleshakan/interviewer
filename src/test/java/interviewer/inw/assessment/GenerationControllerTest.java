package interviewer.inw.assessment;

import interviewer.inw.assessment.GenerationJobs.Outcome;
import interviewer.inw.assessment.GenerationJobs.Start;
import interviewer.inw.config.ApiExceptionHandler;
import interviewer.inw.llm.LlmException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpSession;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class GenerationControllerTest {

    private static final Instant NOW = Instant.parse("2026-12-15T09:00:00Z");

    private final GenerationJobs jobs = mock(GenerationJobs.class);
    private final GenerationController controller = new GenerationController(jobs);
    private final MockHttpSession session = new MockHttpSession();

    @Test
    void aNewJobIsAcceptedAndRememberedInTheSession() {
        GenerationStatus status = status("job-1", Seniority.MID);
        when(jobs.start(Seniority.MID, "alice", null)).thenReturn(new Start(Outcome.CREATED, status));

        ResponseEntity<?> response = controller.start("mid", session, () -> "alice");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(response.getBody()).isEqualTo(status);
        assertThat(session.getAttribute(GenerationController.SESSION_KEY)).isEqualTo("job-1");
    }

    @Test
    void aJobBuiltFromTheBankIsAcceptedAlreadyDoneWithSourceBank() {
        GenerationJob job = new GenerationJob("job-b", Seniority.SENIOR, GenerationJob.Source.GENERATED, "alice", NOW);
        job.completed(new GeneratedAssessment(List.of(), null, null), List.of(new QuestionRef("MC", 7)),
                GenerationJob.Source.BANK, NOW);
        GenerationStatus status = job.view(NOW, null, null, false);
        when(jobs.start(Seniority.SENIOR, "alice", null)).thenReturn(new Start(Outcome.CREATED, status));

        ResponseEntity<?> response = controller.start("senior", session, () -> "alice");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        JsonNode json = JsonMapper.builder().build().valueToTree(response.getBody());
        assertThat(json.path("status").asString()).isEqualTo("DONE");
        assertThat(json.path("source").asString()).isEqualTo("BANK");
        assertThat(json.path("elapsedSeconds").asLong()).isZero();
        assertThat(json.path("stages")).allSatisfy(stage -> assertThat(stage.path("state").asString())
                .isEqualTo("skipped"));
        assertThat(json.path("stageLabel").isNull()).isTrue();
        assertThat(json.toString()).doesNotContain("refs").doesNotContain("bankId");
        assertThat(session.getAttribute(GenerationController.SESSION_KEY)).isEqualTo("job-b");
    }

    @Test
    void aMissingPrincipalMeansNoUserName() {
        GenerationStatus status = status("job-1", Seniority.MID);
        when(jobs.start(Seniority.MID, null, null)).thenReturn(new Start(Outcome.CREATED, status));

        assertThat(controller.start("mid", session, null).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        verify(jobs).start(Seniority.MID, null, null);
    }

    @Test
    void theSessionsJobOfTheSameLevelIsResumed() {
        session.setAttribute(GenerationController.SESSION_KEY, "job-1");
        GenerationStatus status = status("job-1", Seniority.MID);
        when(jobs.start(Seniority.MID, null, "job-1")).thenReturn(new Start(Outcome.RESUMED, status));

        ResponseEntity<?> response = controller.start("mid", session, null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isEqualTo(status);
    }

    @Test
    void anotherLevelInProgressIsAConflictNamingThatLevel() {
        session.setAttribute(GenerationController.SESSION_KEY, "job-1");
        when(jobs.start(Seniority.JUNIOR, null, "job-1"))
                .thenReturn(new Start(Outcome.OTHER_LEVEL_ACTIVE, status("job-1", Seniority.SENIOR)));

        ResponseEntity<?> response = controller.start("junior", session, null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody()).isEqualTo(Map.of("message",
                "An assessment for the Senior level is already being prepared. Cancel it first.", "level", "senior"));
        assertThat(session.getAttribute(GenerationController.SESSION_KEY)).isEqualTo("job-1");
    }

    @Test
    void anUnknownLevelIsABadRequest() {
        assertThat(controller.start("expert", session, null).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        verify(jobs, never()).start(any(), any(), any());
    }

    @Test
    void claudeDownIsABadGateway() {
        LlmException down = new LlmException("Cannot reach the Claude API.");
        when(jobs.start(Seniority.MID, null, null)).thenThrow(down);

        assertThatThrownBy(() -> controller.start("mid", session, null)).isSameAs(down);
        ResponseEntity<?> response = new ApiExceptionHandler().handleLlmError(down);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
        assertThat(response.getBody()).isEqualTo(Map.of("message", down.getMessage()));
        assertThat(session.getAttribute(GenerationController.SESSION_KEY)).isNull();
    }

    @Test
    void aFullQueueIsServiceUnavailable() {
        when(jobs.start(Seniority.MID, null, null)).thenReturn(new Start(Outcome.QUEUE_FULL, null));

        ResponseEntity<?> response = controller.start("mid", session, null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getBody()).isEqualTo(Map.of("message",
                "The server is busy preparing other assessments. Please try again in a few minutes."));
        assertThat(session.getAttribute(GenerationController.SESSION_KEY)).isNull();
    }

    @Test
    void withoutAJobStatusAndCancelAreNotFound() {
        when(jobs.find(any())).thenReturn(Optional.empty());

        ResponseEntity<?> status = controller.status(session);
        assertThat(status.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(status.getBody()).isEqualTo(Map.of("message", "No assessment is being prepared."));
        assertThat(controller.cancel(session).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void theStatusIsReadAndTheJobCancelledAndForgotten() {
        GenerationJob job = new GenerationJob("job-1", Seniority.MID, GenerationJob.Source.GENERATED, NOW);
        GenerationStatus status = status("job-1", Seniority.MID);
        session.setAttribute(GenerationController.SESSION_KEY, "job-1");
        when(jobs.find("job-1")).thenReturn(Optional.of(job));
        when(jobs.status(job)).thenReturn(status);
        when(jobs.cancel("job-1")).thenReturn(true);

        assertThat(controller.status(session).getBody()).isEqualTo(status);
        assertThat(controller.cancel(session).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(session.getAttribute(GenerationController.SESSION_KEY)).isNull();
    }

    @Test
    void theStatusJsonHasTheContractsShape() {
        GenerationJob job = new GenerationJob("job-1", Seniority.MID, GenerationJob.Source.GENERATED, NOW);
        job.begin(NOW);
        job.stage(GenerationStage.WRITING_QUESTIONS);
        job.stage(GenerationStage.CHECKING_QUESTIONS);

        JsonNode json = JsonMapper.builder().build().valueToTree(job.view(NOW.plusSeconds(95), 240L, null, false));

        assertThat(json.path("jobId").asString()).isEqualTo("job-1");
        assertThat(json.path("level").asString()).isEqualTo("mid");
        assertThat(json.path("levelLabel").asString()).isEqualTo("Mid-Level");
        assertThat(json.path("status").asString()).isEqualTo("RUNNING");
        assertThat(json.path("source").asString()).isEqualTo("GENERATED");
        assertThat(json.path("stages").path(1).path("key").asString()).isEqualTo("CHECKING_QUESTIONS");
        assertThat(json.path("stages").path(1).path("label").asString()).isEqualTo("Checking the questions");
        assertThat(json.path("stages").path(1).path("state").asString()).isEqualTo("current");
        assertThat(json.path("stages").path(0).path("state").asString()).isEqualTo("done");
        assertThat(json.path("stageLabel").asString()).isEqualTo("Checking the questions");
        assertThat(json.path("elapsedSeconds").asLong()).isEqualTo(95);
        assertThat(json.path("typicalSeconds").asLong()).isEqualTo(240);
        assertThat(json.path("queuePosition").isNull()).isTrue();
        assertThat(json.path("modelBusy").asBoolean()).isFalse();
        assertThat(json.path("message").isNull()).isTrue();
    }

    private static GenerationStatus status(String id, Seniority level) {
        return new GenerationJob(id, level, GenerationJob.Source.GENERATED, NOW).view(NOW, null, 1, false);
    }
}
