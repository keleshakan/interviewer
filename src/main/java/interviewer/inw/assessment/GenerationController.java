package interviewer.inw.assessment;

import interviewer.inw.llm.LlmException;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.util.Map;
import java.util.Optional;

/**
 * Prepares an assessment in the background: the page starts a job, polls its progress and, once it is done, calls
 * {@code POST /api/assessment/start}. The session holds only the job id.
 */
@RestController
@RequestMapping("/api/assessment/generation")
public class GenerationController {

    /** The id of the session's job; {@link AssessmentController} removes it when the assessment starts. */
    static final String SESSION_KEY = "generationJob";

    static final String NO_JOB = "No assessment is being prepared.";

    private final GenerationJobs jobs;

    public GenerationController(GenerationJobs jobs) {
        this.jobs = jobs;
    }

    /**
     * 202 for a new job (already DONE with source BANK when the question bank could build it), 200 when the session's
     * job of this level is resumed (for example after a refresh).
     */
    @PostMapping
    public ResponseEntity<?> start(@RequestParam String level, HttpSession session, Principal principal) {
        Seniority seniority = Seniority.fromValue(level).orElse(null);
        if (seniority == null) {
            return ResponseEntity.badRequest().body(Map.of("message", "Unknown seniority level: " + level));
        }
        // The user's name decides which bank questions are new to them.
        GenerationJobs.Start started = jobs.start(seniority, principal == null ? null : principal.getName(),
                (String) session.getAttribute(SESSION_KEY));
        return switch (started.outcome()) {
            case CREATED -> {
                session.setAttribute(SESSION_KEY, started.status().jobId());
                yield ResponseEntity.status(HttpStatus.ACCEPTED).body(started.status());
            }
            case RESUMED -> ResponseEntity.ok(started.status());
            case OTHER_LEVEL_ACTIVE -> ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                    "message", "An assessment for the " + started.status().levelLabel()
                            + " level is already being prepared. Cancel it first.",
                    "level", started.status().level()));
            case QUEUE_FULL -> ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("message",
                    "The server is busy preparing other assessments. Please try again in a few minutes."));
        };
    }

    @GetMapping
    public ResponseEntity<?> status(HttpSession session) {
        Optional<GenerationStatus> status = jobs.find((String) session.getAttribute(SESSION_KEY)).map(jobs::status);
        return status.<ResponseEntity<?>>map(ResponseEntity::ok).orElseGet(GenerationController::noJob);
    }

    /** Stops the session's job (a queued one never runs) and forgets it. */
    @DeleteMapping
    public ResponseEntity<?> cancel(HttpSession session) {
        String id = (String) session.getAttribute(SESSION_KEY);
        session.removeAttribute(SESSION_KEY);
        return jobs.cancel(id) ? ResponseEntity.noContent().build() : noJob();
    }

    @ExceptionHandler(LlmException.class)
    public ResponseEntity<?> handleLlmError(LlmException e) {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of("message", e.getMessage()));
    }

    static ResponseEntity<?> noJob() {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("message", NO_JOB));
    }
}
