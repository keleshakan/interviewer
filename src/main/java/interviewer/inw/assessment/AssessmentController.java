package interviewer.inw.assessment;

import jakarta.servlet.http.HttpSession;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/assessment")
public class AssessmentController {

    // Answers stay server-side so the browser never receives the correct options before submitting.
    private static final String SESSION_KEY = "currentAssessment";

    private final AssessmentGenerator generator;

    public AssessmentController(AssessmentGenerator generator) {
        this.generator = generator;
    }

    @PostMapping
    public ResponseEntity<?> create(@RequestParam String level, HttpSession session) {
        Seniority seniority = Seniority.fromValue(level).orElse(null);
        if (seniority == null) {
            return ResponseEntity.badRequest().body(Map.of("message", "Unknown seniority level: " + level));
        }

        GeneratedAssessment assessment = generator.generate(seniority);
        session.setAttribute(SESSION_KEY, assessment);
        return ResponseEntity.ok(AssessmentView.from(seniority, assessment));
    }

    @PostMapping("/submit")
    public ResponseEntity<?> submit(@RequestBody SubmissionRequest request, HttpSession session) {
        GeneratedAssessment assessment = (GeneratedAssessment) session.getAttribute(SESSION_KEY);
        if (assessment == null) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("message", "No active assessment. Please start a new one."));
        }

        List<GeneratedAssessment.MultipleChoiceQuestion> questions = assessment.multipleChoiceQuestions();
        List<QuestionResult> results = new ArrayList<>();
        int correct = 0;
        for (int i = 0; i < questions.size(); i++) {
            Integer answer = request.multipleChoiceAnswers() != null && i < request.multipleChoiceAnswers().size()
                    ? request.multipleChoiceAnswers().get(i) : null;
            GeneratedAssessment.MultipleChoiceQuestion q = questions.get(i);
            boolean isCorrect = answer != null && answer == q.correctOptionIndex();
            if (isCorrect) {
                correct++;
            }
            results.add(new QuestionResult(answer, q.correctOptionIndex(), isCorrect, q.explanation()));
        }

        session.removeAttribute(SESSION_KEY);
        return ResponseEntity.ok(new SubmissionResult(correct, questions.size(), results));
    }

    @ExceptionHandler(AssessmentGenerationException.class)
    public ResponseEntity<?> handleGenerationError(AssessmentGenerationException e) {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of("message", e.getMessage()));
    }

    public record SubmissionRequest(List<Integer> multipleChoiceAnswers, String codingAnswer, String classicAnswer) {
    }

    public record QuestionResult(Integer yourAnswer, int correctOptionIndex, boolean correct, String explanation) {
    }

    public record SubmissionResult(int correctCount, int totalCount, List<QuestionResult> multipleChoiceResults) {
    }

    public record AssessmentView(
            String level,
            String levelLabel,
            List<MultipleChoiceView> multipleChoiceQuestions,
            GeneratedAssessment.CodingQuestion codingQuestion,
            String classicQuestion
    ) {
        static AssessmentView from(Seniority seniority, GeneratedAssessment a) {
            List<MultipleChoiceView> mc = a.multipleChoiceQuestions().stream()
                    .map(q -> new MultipleChoiceView(q.topic(), q.question(), q.options()))
                    .toList();
            return new AssessmentView(seniority.value(), seniority.label(), mc, a.codingQuestion(),
                    a.classicQuestion().question());
        }
    }

    public record MultipleChoiceView(String topic, String question, List<String> options) {
    }
}
