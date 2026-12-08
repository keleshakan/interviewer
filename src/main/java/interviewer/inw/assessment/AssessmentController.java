package interviewer.inw.assessment;

import interviewer.inw.grading.GradingService;
import interviewer.inw.learning.GradedQuestion;
import interviewer.inw.learning.LearningService;
import interviewer.inw.llm.LlmException;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.io.Serializable;
import java.security.Principal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/assessment")
public class AssessmentController {

    // Answers stay server-side so the browser never receives the correct options before submitting.
    private static final String SESSION_KEY = "currentAssessment";

    private final AssessmentGenerator generator;
    private final LearningService learningService;
    private final GradingService gradingService;

    public AssessmentController(AssessmentGenerator generator, LearningService learningService,
                                GradingService gradingService) {
        this.generator = generator;
        this.learningService = learningService;
        this.gradingService = gradingService;
    }

    @PostMapping
    public ResponseEntity<?> create(@RequestParam String level, HttpSession session) {
        Seniority seniority = Seniority.fromValue(level).orElse(null);
        if (seniority == null) {
            return ResponseEntity.badRequest().body(Map.of("message", "Unknown seniority level: " + level));
        }

        GeneratedAssessment assessment = generator.generate(seniority);
        String id = UUID.randomUUID().toString();
        session.setAttribute(SESSION_KEY, new StoredAssessment(id, seniority, assessment));
        return ResponseEntity.ok(AssessmentView.from(id, seniority, assessment));
    }

    @PostMapping("/submit")
    public ResponseEntity<?> submit(@RequestBody SubmissionRequest request, HttpSession session, Principal principal) {
        StoredAssessment stored = (StoredAssessment) session.getAttribute(SESSION_KEY);
        if (stored == null) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("message", "No active assessment. Please start a new one."));
        }
        // A newer generation (refresh, another tab, Try Again) replaces the stored one; never grade against it.
        if (!stored.id().equals(request.assessmentId())) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("message", "This assessment was replaced by a newer one (for example after a refresh "
                            + "or in another tab). Please start a new assessment."));
        }
        GeneratedAssessment assessment = stored.assessment();

        List<GeneratedAssessment.MultipleChoiceQuestion> questions = assessment.multipleChoiceQuestions();
        List<QuestionResult> results = new ArrayList<>();
        List<GradedQuestion> graded = new ArrayList<>();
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
            graded.add(new GradedQuestion(q, answer, isCorrect));
        }

        // Saved before clearing the session, so a failed save can be retried by submitting again.
        Long resultId = learningService.record(principal.getName(), stored.level(), graded,
                request.codingAnswer(), request.classicAnswer());
        session.removeAttribute(SESSION_KEY);
        // Runs after the result is committed; the page polls GET /api/assessment/results/{id}/evaluation.
        gradingService.gradeInBackground(resultId, assessment);
        return ResponseEntity.ok(new SubmissionResult(resultId, correct, questions.size(), results));
    }

    @ExceptionHandler(LlmException.class)
    public ResponseEntity<?> handleLlmError(LlmException e) {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of("message", e.getMessage()));
    }

    record StoredAssessment(String id, Seniority level, GeneratedAssessment assessment) implements Serializable {
    }

    public record SubmissionRequest(String assessmentId, List<Integer> multipleChoiceAnswers, String codingAnswer,
                                    String classicAnswer) {
    }

    public record QuestionResult(Integer yourAnswer, int correctOptionIndex, boolean correct, String explanation) {
    }

    public record SubmissionResult(Long resultId, int correctCount, int totalCount,
                                   List<QuestionResult> multipleChoiceResults) {
    }

    public record AssessmentView(
            String id,
            String level,
            String levelLabel,
            List<MultipleChoiceView> multipleChoiceQuestions,
            CodingQuestionView codingQuestion,
            ClassicQuestionView classicQuestion
    ) {
        static AssessmentView from(String id, Seniority seniority, GeneratedAssessment a) {
            List<MultipleChoiceView> mc = a.multipleChoiceQuestions().stream()
                    .map(q -> new MultipleChoiceView(q.topic(), q.scenario(), q.code(), q.question(), q.options()))
                    .toList();
            return new AssessmentView(id, seniority.value(), seniority.label(), mc,
                    CodingQuestionView.from(a.codingQuestion()),
                    new ClassicQuestionView(a.classicQuestion().scenario(), a.classicQuestion().question()));
        }
    }

    /** The classic question without the expected key points. */
    public record ClassicQuestionView(String scenario, String question) {
    }

    public record MultipleChoiceView(String topic, String scenario, String code, String question,
                                     List<String> options) {
    }

    /** The coding question without the reference solution and the hidden tests. */
    public record CodingQuestionView(String title, String scenario, String description, String exampleInput,
                                     String exampleOutput, String constraints, String starterCode, boolean hasTests) {
        static CodingQuestionView from(GeneratedAssessment.CodingQuestion q) {
            return new CodingQuestionView(q.title(), q.scenario(), q.description(), q.exampleInput(),
                    q.exampleOutput(), q.constraints(), q.starterCode(),
                    q.testCases() != null && !q.testCases().isEmpty());
        }
    }
}
