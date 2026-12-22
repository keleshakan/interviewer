package interviewer.inw.learning;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.util.List;

@RestController
@RequestMapping("/api/learning")
public class LearningController {

    private final LearningService learningService;

    public LearningController(LearningService learningService) {
        this.learningService = learningService;
    }

    @GetMapping
    public ResponseEntity<LearningOverview> overview(Principal principal) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(learningService.overview(principal.getName()));
    }

    /** The user's past assessments, newest first. Not cached: it is personal data. */
    @GetMapping("/results")
    public ResponseEntity<List<ResultSummary>> results(Principal principal) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(learningService.results(principal.getName()));
    }

    /** Progress over time for the progress page. Not cached: it is personal data. */
    @GetMapping("/trends")
    public ResponseEntity<TrendsView> trends(Principal principal) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(learningService.trends(principal.getName()));
    }

    /** One past assessment with its answer key (it is submitted). 404 with no body also hides other users' results. */
    @GetMapping("/results/{id}")
    public ResponseEntity<ResultDetail> result(@PathVariable Long id, Principal principal) {
        return learningService.result(principal.getName(), id)
                .map(detail -> ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(detail))
                .orElse(ResponseEntity.notFound().build());
    }
}
