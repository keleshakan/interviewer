package interviewer.inw.grading;

import interviewer.inw.assessment.GeneratedAssessment.CodingQuestion;
import interviewer.inw.assessment.GeneratedAssessment.Example;
import interviewer.inw.assessment.GeneratedAssessment.TestCase;
import interviewer.inw.assessment.Seniority;
import interviewer.inw.learning.AnswerEvaluation;
import interviewer.inw.learning.AnswerType;
import interviewer.inw.learning.AssessmentResult;
import interviewer.inw.learning.AssessmentResultRepository;
import interviewer.inw.learning.GradingStatus;
import interviewer.inw.learning.LearningService;
import interviewer.inw.learning.SectionSeconds;
import interviewer.inw.learning.FocusLoss;
import interviewer.inw.user.User;
import interviewer.inw.user.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The solution panel's data: who may read it, when, and that it never carries the harness or tests. */
class SolutionsTest {

    private static final String HARNESS = "HARNESS_SECRET_MARKER";
    private static final TestCase TEST = new TestCase("TEST_INPUT_MARKER", "TEST_OUTPUT_MARKER");

    private final AssessmentResultRepository results = mock(AssessmentResultRepository.class);
    private final GradingService service = new GradingService(null, null, null, results);
    private final GradingController controller = new GradingController(service);

    private static CodingQuestion question(String title, String reference, List<TestCase> tests) {
        return new CodingQuestion(title, "Easy", "Add two numbers.", List.of("a", "b"),
                List.of(new Example("1\n2", "3")), "small numbers", "// starter", HARNESS, reference, tests);
    }

    /** A result saved through the real LearningService, so the snapshot is what production would store. */
    private AssessmentResult saved(String owner, List<CodingQuestion> questions) {
        AssessmentResultRepository repo = mock(AssessmentResultRepository.class);
        UserRepository users = mock(UserRepository.class);
        when(users.findByUsername(owner)).thenReturn(Optional.of(new User(owner, "x")));
        when(repo.save(any())).thenAnswer(i -> i.getArgument(0));
        new LearningService(repo, null, users).record(owner, Seniority.MID, List.of(),
                List.of("code one", "code two"), questions, new SectionSeconds(1, 2, 3), FocusLoss.NONE);
        org.mockito.ArgumentCaptor<AssessmentResult> captor = org.mockito.ArgumentCaptor.forClass(AssessmentResult.class);
        org.mockito.Mockito.verify(repo).save(captor.capture());
        AssessmentResult result = captor.getValue();
        when(results.findById(7L)).thenReturn(Optional.of(result));
        return result;
    }

    private static List<CodingQuestion> two() {
        return List.of(question("Sum", "ref one", List.of(TEST)), question("Max", "ref two", List.of()));
    }

    private static void finish(AssessmentResult result) {
        result.getEvaluations().forEach(e -> e.completeCoding(80, "ok", 2, 3, 7));
    }

    @Test
    void theOwnerGetsBothSolutionsInOrder() {
        AssessmentResult result = saved("alice", two());
        finish(result);

        SolutionsView view = service.solutions(7L, "alice").orElseThrow();

        assertThat(view.solutions()).extracting(SolutionsView.Solution::key).containsExactly("coding", "coding2");
        SolutionsView.Solution first = view.solutions().getFirst();
        assertThat(first.status()).isEqualTo(GradingStatus.DONE);
        assertThat(first.available()).isTrue();
        assertThat(first.problem().title()).isEqualTo("Sum");
        assertThat(first.problem().examples()).containsExactly(new SolutionsView.Example("1\n2", "3"));
        assertThat(first.problem().constraints()).isEqualTo("small numbers");
        assertThat(first.yourCode()).isEqualTo("code one");
        assertThat(first.referenceSolution()).isEqualTo("ref one");
        assertThat(first.verified()).isTrue();
        assertThat(first.testsPassed()).isEqualTo(2);
        assertThat(first.testsTotal()).isEqualTo(3);
        SolutionsView.Solution second = view.solutions().get(1);
        assertThat(second.referenceSolution()).isEqualTo("ref two");
        // No tests were built for this question, so the reference was never run against anything.
        assertThat(second.verified()).isFalse();
    }

    @Test
    void anotherUserGetsNothing() {
        finish(saved("alice", two()));

        assertThat(service.solutions(7L, "mallory")).isEmpty();
        assertThat(controller.solutions(7L, () -> "mallory").getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void anUnknownResultGetsNothing() {
        when(results.findById(99L)).thenReturn(Optional.empty());

        assertThat(service.solutions(99L, "alice")).isEmpty();
        assertThat(controller.solutions(99L, () -> "alice").getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void whileAnAnswerIsPendingTheSolutionsStayClosed() {
        AssessmentResult result = saved("alice", two());
        result.getEvaluations().getFirst().completeCoding(80, "ok", 2, 3, 7);

        assertThatThrownBy(() -> service.solutions(7L, "alice")).isInstanceOf(SolutionsNotReadyException.class);
        ResponseEntity<?> response = controller.handleNotReady(new SolutionsNotReadyException());
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody().toString()).contains("still being graded");
    }

    @Test
    void aFailedGradingStillOpensTheSolution() {
        AssessmentResult result = saved("alice", two());
        result.getEvaluations().forEach(AnswerEvaluation::fail);

        SolutionsView view = service.solutions(7L, "alice").orElseThrow();

        assertThat(view.solutions()).extracting(SolutionsView.Solution::status)
                .containsOnly(GradingStatus.FAILED);
        assertThat(view.solutions().getFirst().referenceSolution()).isEqualTo("ref one");
        assertThat(view.solutions().getFirst().testsTotal()).isNull();
    }

    @Test
    void anOlderResultWithoutASnapshotShowsOnlyTheCandidatesCode() {
        User alice = new User("alice", "x");
        AssessmentResult old = new AssessmentResult(alice, Seniority.MID, 1, 10, Instant.parse("2026-12-01T10:00:00Z"));
        AnswerEvaluation evaluation = new AnswerEvaluation(AnswerType.CODING, "old code");
        evaluation.completeCoding(50, "fine", 1, 2, 5);
        old.addEvaluation(evaluation);
        when(results.findById(7L)).thenReturn(Optional.of(old));

        SolutionsView.Solution solution = service.solutions(7L, "alice").orElseThrow().solutions().getFirst();

        assertThat(solution.available()).isFalse();
        assertThat(solution.problem()).isNull();
        assertThat(solution.referenceSolution()).isNull();
        assertThat(solution.verified()).isFalse();
        assertThat(solution.yourCode()).isEqualTo("old code");
    }

    @Test
    void aResultWithOneCodingAnswerAndAClassicRowGivesOneEntry() {
        AssessmentResult old = new AssessmentResult(new User("alice", "x"), Seniority.MID, 1, 10, Instant.now());
        old.addEvaluation(new AnswerEvaluation(AnswerType.CLASSIC, "essay"));
        AnswerEvaluation coding = new AnswerEvaluation(AnswerType.CODING, null);
        coding.fail();
        old.addEvaluation(coding);
        when(results.findById(7L)).thenReturn(Optional.of(old));

        List<SolutionsView.Solution> solutions = service.solutions(7L, "alice").orElseThrow().solutions();

        assertThat(solutions).hasSize(1);
        assertThat(solutions.getFirst().key()).isEqualTo("coding");
        assertThat(solutions.getFirst().yourCode()).isEmpty();
    }

    @Test
    void aMissingReferenceSolutionIsNull() {
        finish(saved("alice", List.of(question("Sum", null, List.of(TEST)), question("Max", "ref", List.of(TEST)))));

        SolutionsView.Solution first = service.solutions(7L, "alice").orElseThrow().solutions().getFirst();

        assertThat(first.available()).isTrue();
        assertThat(first.referenceSolution()).isNull();
    }

    @Test
    void theJsonNeverContainsTheHarnessOrTests() {
        finish(saved("alice", two()));
        ResponseEntity<SolutionsView> response = controller.solutions(7L, () -> "alice");

        String json = JsonMapper.builder().build().writeValueAsString(response.getBody());

        assertThat(json).contains("ref one", "code one", "Add two numbers.")
                .doesNotContain("HARNESS_SECRET_MARKER", "TEST_INPUT_MARKER", "TEST_OUTPUT_MARKER")
                .doesNotContainIgnoringCase("harness").doesNotContain("testCases", "expectedOutput");
    }

    @Test
    void theAnswerIsNotCached() {
        finish(saved("alice", two()));

        ResponseEntity<SolutionsView> response = controller.solutions(7L, () -> "alice");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getCacheControl()).contains("no-store");
    }
}
