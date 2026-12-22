package interviewer.inw.practice;

import interviewer.inw.assessment.AssessmentController;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Practice mode: questions from the bank, no timer, the key of a question only after it is answered. The session lives
 * in the HTTP session, which login clears, so it never carries over to another user.
 */
@RestController
@RequestMapping("/api/practice")
public class PracticeController {

    static final String SESSION_KEY = "quizSession";
    static final String ASSESSMENT_RUNNING = "Finish or leave your running assessment before practising.";

    /** @param topics empty or missing means all topics; @param count null means 10, allowed 1 to 20 */
    public record StartRequest(String level, List<String> topics, Integer count) {
    }

    public record AnswerRequest(String sessionId, Integer number, Integer answer) {
    }

    private final PracticeService service;

    public PracticeController(PracticeService service) {
        this.service = service;
    }

    @PostMapping("/start")
    public ResponseEntity<QuizView> start(@RequestBody StartRequest request, HttpSession session,
                                          Principal principal) {
        // Submitting or ending an assessment removes the attribute, so its presence means one is still running.
        if (session.getAttribute(AssessmentController.SESSION_KEY) != null) {
            throw PracticeException.conflict(ASSESSMENT_RUNNING);
        }
        PracticeService.Started started = service.start(principal.getName(), request.level(), request.topics(),
                request.count());
        session.setAttribute(SESSION_KEY, started.session());
        return noStore(started.view());
    }

    @PostMapping("/answer")
    public ResponseEntity<QuizView.QuizAnswerResult> answer(@RequestBody AnswerRequest request, HttpSession session,
                                                            Principal principal) {
        Object current = session.getAttribute(SESSION_KEY);
        QuizView.QuizAnswerResult result = service.answer(current instanceof QuizSession quiz ? quiz : null,
                principal.getName(), request.sessionId(), request.number(), request.answer());
        // Stored again, so a session store that copies attributes also sees the answer.
        session.setAttribute(SESSION_KEY, current);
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

    /** A missing or malformed body: the global handler does not cover it. */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, String>> unreadable(HttpMessageNotReadableException e,
                                                          HttpServletRequest request) {
        String uri = request == null ? null : request.getRequestURI();
        String message = uri != null && uri.endsWith("/answer") ? "The answer could not be read."
                : "The request is not valid. Check the level, topics and count.";
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).cacheControl(CacheControl.noStore())
                .body(Map.of("message", message));
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
