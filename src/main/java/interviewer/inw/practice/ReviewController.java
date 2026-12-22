package interviewer.inw.practice;

import interviewer.inw.assessment.AssessmentController;
import interviewer.inw.learning.LearningService;
import interviewer.inw.learning.ReviewSummary;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Review of past mistakes: the summary for the dashboard, and sessions of due questions. Shares the session attribute
 * and the JSON shape of practice, so one quiz page serves both. Starting a session replaces a practice session and the
 * other way round.
 */
@RestController
@RequestMapping("/api/review")
public class ReviewController {

    static final String ASSESSMENT_RUNNING = "Finish or leave your running assessment before reviewing.";

    /** @param count null means 10, allowed 1 to 20; the whole body may be missing */
    public record StartRequest(Integer count) {
    }

    private final ReviewSessionService service;
    private final LearningService learning;

    public ReviewController(ReviewSessionService service, LearningService learning) {
        this.service = service;
        this.learning = learning;
    }

    @GetMapping("/summary")
    public ResponseEntity<ReviewSummary> summary(Principal principal) {
        return noStore(learning.reviewSummary(principal.getName()));
    }

    @PostMapping("/start")
    public ResponseEntity<QuizView> start(@RequestBody(required = false) StartRequest request, HttpSession session,
                                          Principal principal) {
        // Submitting or ending an assessment removes the attribute, so its presence means one is still running.
        if (session.getAttribute(AssessmentController.SESSION_KEY) != null) {
            throw PracticeException.conflict(ASSESSMENT_RUNNING);
        }
        ReviewSessionService.Started started = service.start(principal.getName(),
                request == null ? null : request.count());
        session.setAttribute(PracticeController.SESSION_KEY, started.session());
        return noStore(started.view());
    }

    @PostMapping("/answer")
    public ResponseEntity<QuizView.ReviewAnswerResult> answer(@RequestBody PracticeController.AnswerRequest request,
                                                              HttpSession session, Principal principal) {
        Object current = session.getAttribute(PracticeController.SESSION_KEY);
        QuizView.ReviewAnswerResult result = service.answer(current instanceof QuizSession quiz ? quiz : null,
                principal.getName(), request.sessionId(), request.number(), request.answer());
        // Stored again, so a session store that copies attributes also sees the answer.
        session.setAttribute(PracticeController.SESSION_KEY, current);
        return noStore(result);
    }

    @ExceptionHandler(PracticeException.class)
    public ResponseEntity<Map<String, String>> handle(PracticeException e) {
        Map<String, String> body = new LinkedHashMap<>();
        body.put("message", e.getMessage());
        if (e.code() != null) {
            body.put("code", e.code());
        }
        return ResponseEntity.status(e.status()).cacheControl(CacheControl.noStore()).body(body);
    }

    /** A malformed body: the global handler does not cover it. */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, String>> unreadable(HttpMessageNotReadableException e,
                                                          HttpServletRequest request) {
        String uri = request == null ? null : request.getRequestURI();
        String message = uri != null && uri.endsWith("/answer") ? "The answer could not be read."
                : "The request is not valid. Check the number of questions.";
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).cacheControl(CacheControl.noStore())
                .body(Map.of("message", message));
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
