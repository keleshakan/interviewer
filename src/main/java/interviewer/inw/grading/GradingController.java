package interviewer.inw.grading;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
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

    /** Polled by the result page until neither part is PENDING. 404 also hides other users' results. */
    @GetMapping("/{id}/evaluation")
    public ResponseEntity<EvaluationView> evaluation(@PathVariable Long id, Principal principal) {
        return gradingService.evaluation(id, principal.getName())
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    /**
     * The problem, the candidate's code and the reference solution of each coding answer. Opens when grading is no
     * longer PENDING; 404 also hides other users' results. Not cached: it holds the user's code and a solution.
     */
    @GetMapping("/{id}/solutions")
    public ResponseEntity<SolutionsView> solutions(@PathVariable Long id, Principal principal) {
        return gradingService.solutions(id, principal.getName())
                .map(view -> ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(view))
                .orElse(ResponseEntity.notFound().build());
    }

    @ExceptionHandler(SolutionsNotReadyException.class)
    public ResponseEntity<Map<String, String>> handleNotReady(SolutionsNotReadyException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("message", e.getMessage()));
    }
}
