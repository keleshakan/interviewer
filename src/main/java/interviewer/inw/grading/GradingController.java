package interviewer.inw.grading;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.util.Map;

@RestController
@RequestMapping("/api/assessment/results")
public class GradingController {

    private final GradingService gradingService;

    public GradingController(GradingService gradingService) {
        this.gradingService = gradingService;
    }

    /**
     * Polled by the result page until neither answer is PENDING. 404 also hides other users' results. Not cached: once
     * graded it holds the candidate's answers and the answer key.
     */
    @GetMapping("/{id}/evaluation")
    public ResponseEntity<EvaluationView> evaluation(@PathVariable Long id, Principal principal) {
        return gradingService.evaluation(id, principal.getName())
                .map(view -> ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(view))
                .orElse(ResponseEntity.notFound().build());
    }

    /**
     * The details of one graded answer ({@code key} "review" or "design") for the result panel. 404 also hides other
     * users' results and unknown keys; 409 while that answer is still being graded. Not cached: it holds the
     * candidate's answer and the answer key.
     */
    @GetMapping("/{id}/review/{key}")
    public ResponseEntity<ReviewView> review(@PathVariable Long id, @PathVariable String key, Principal principal) {
        return gradingService.review(id, key, principal.getName())
                .map(view -> ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(view))
                .orElse(ResponseEntity.notFound().build());
    }

    @ExceptionHandler(ReviewNotReadyException.class)
    public ResponseEntity<Map<String, String>> notReady(ReviewNotReadyException e) {
        return ResponseEntity.status(409).body(Map.of("message", e.getMessage()));
    }
}
