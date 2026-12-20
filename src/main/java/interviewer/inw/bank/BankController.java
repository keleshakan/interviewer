package interviewer.inw.bank;

import interviewer.inw.assessment.Seniority;
import interviewer.inw.llm.LlmException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The question bank: what it holds (counts only, the questions themselves never leave the server) and the background
 * generator that fills it.
 */
@RestController
@RequestMapping("/api/bank")
public class BankController {

    /** @param levels "junior", "mid" or "senior"; targets are optional, null means until stopped */
    public record StartRequest(List<String> levels, Integer targetMcPerLevel, Integer targetCodingPerLevel,
                               Boolean acknowledgeNoGauge) {
    }

    private final QuestionBank bank;
    private final BankGenerationService generation;

    public BankController(QuestionBank bank, BankGenerationService generation) {
        this.bank = bank;
        this.generation = generation;
    }

    @GetMapping("/stats")
    public BankStats stats() {
        return bank.stats();
    }

    @GetMapping("/generation")
    public BankGenerationStatus generationStatus() {
        return generation.status();
    }

    @PostMapping("/generation")
    public ResponseEntity<?> start(@RequestBody(required = false) StartRequest request) {
        if (request == null || request.levels() == null || request.levels().isEmpty()) {
            throw new BankStartException(400, "NO_LEVEL", "Choose at least one level.");
        }
        List<Seniority> levels = new ArrayList<>();
        for (String value : request.levels()) {
            levels.add(Seniority.fromValue(value == null ? "" : value.strip()).orElseThrow(() ->
                    new BankStartException(400, "UNKNOWN_LEVEL", "Unknown level: " + value
                            + ". Choose junior, mid or senior.")));
        }
        BankGenerationStatus status = generation.start(new BankRunOptions(levels, request.targetMcPerLevel(),
                request.targetCodingPerLevel(), Boolean.TRUE.equals(request.acknowledgeNoGauge())));
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(status);
    }

    /** 202 while a run is stopping, 200 with the current status when nothing runs. */
    @DeleteMapping("/generation")
    public ResponseEntity<BankGenerationStatus> stop() {
        BankGenerationStatus status = generation.stop();
        return status.state() == BankRunState.STOPPING ? ResponseEntity.status(HttpStatus.ACCEPTED).body(status)
                : ResponseEntity.ok(status);
    }

    @ExceptionHandler(BankStartException.class)
    public ResponseEntity<?> handleRefused(BankStartException e) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("message", e.getMessage());
        body.put("code", e.code());
        if (e.resetsAt() != null) {
            body.put("resetsAt", e.resetsAt());
        }
        return ResponseEntity.status(e.status()).body(body);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<?> handleUnreadable(HttpMessageNotReadableException e) {
        return ResponseEntity.badRequest().body(Map.of("message", "The request could not be read. Check the levels and targets."));
    }

    @ExceptionHandler(LlmException.class)
    public ResponseEntity<?> handleLlmError(LlmException e) {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of("message", e.getMessage()));
    }
}
