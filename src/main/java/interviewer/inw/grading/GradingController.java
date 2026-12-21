package interviewer.inw.grading;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;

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
}
