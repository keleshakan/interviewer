package interviewer.inw.learning;

import interviewer.inw.assessment.GeneratedAssessment.CodingQuestion;
import interviewer.inw.assessment.GeneratedAssessment.Example;
import interviewer.inw.assessment.GeneratedAssessment.TestCase;
import interviewer.inw.assessment.Seniority;
import interviewer.inw.user.User;
import interviewer.inw.user.UserRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** What {@link LearningService#record} keeps of the coding questions for the solution panel. */
class LearningServiceRecordTest {

    private final AssessmentResultRepository results = mock(AssessmentResultRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final LearningService service = new LearningService(results, null, users);

    private static CodingQuestion question(String title, String reference, List<TestCase> tests) {
        return new CodingQuestion(title, "Medium", "Describe " + title, List.of("a"),
                List.of(new Example("1", "2")), "limits", "// starter", "HARNESS_SECRET_MARKER", reference, tests);
    }

    private List<AnswerEvaluation> record(List<CodingQuestion> questions) {
        when(users.findByUsername("alice")).thenReturn(Optional.of(new User("alice", "x")));
        when(results.save(any())).thenAnswer(i -> i.getArgument(0));
        service.record("alice", Seniority.MID, List.of(), List.of("one", "two"), questions,
                new SectionSeconds(1, 2, 3), FocusLoss.NONE);
        ArgumentCaptor<AssessmentResult> saved = ArgumentCaptor.forClass(AssessmentResult.class);
        verify(results).save(saved.capture());
        return saved.getValue().getEvaluations();
    }

    @Test
    void bothEvaluationsGetTheirSnapshot() {
        List<AnswerEvaluation> evaluations = record(List.of(
                question("Sum", "ref one", List.of(new TestCase("TEST_INPUT_MARKER", "TEST_OUTPUT_MARKER"))),
                question("Max", "ref two", List.of())));

        assertThat(evaluations).extracting(AnswerEvaluation::getReferenceSolution).containsExactly("ref one", "ref two");
        assertThat(evaluations).extracting(AnswerEvaluation::getSolutionVerified).containsExactly(true, false);
        assertThat(evaluations.getFirst().getProblemJson()).contains("\"title\":\"Sum\"", "Describe Sum", "limits")
                .contains("\"input\":\"1\"");
        assertThat(evaluations.get(1).getProblemJson()).contains("\"title\":\"Max\"");
    }

    @Test
    void theProblemJsonHasNoHarnessOrTests() {
        List<AnswerEvaluation> evaluations = record(List.of(
                question("Sum", "ref", List.of(new TestCase("TEST_INPUT_MARKER", "TEST_OUTPUT_MARKER"))),
                question("Max", "ref", List.of())));

        for (AnswerEvaluation evaluation : evaluations) {
            assertThat(evaluation.getProblemJson()).doesNotContain("HARNESS_SECRET_MARKER", "TEST_INPUT_MARKER",
                    "TEST_OUTPUT_MARKER", "harness", "testCases", "starterCode", "referenceSolution");
            assertThat(evaluation.getReferenceSolution()).doesNotContain("HARNESS_SECRET_MARKER");
        }
    }

    @Test
    void aShorterQuestionListLeavesTheLaterColumnsNull() {
        List<AnswerEvaluation> evaluations = record(List.of(question("Sum", "ref", List.of())));

        assertThat(evaluations.getFirst().getProblemJson()).isNotNull();
        assertThat(evaluations.get(1).getProblemJson()).isNull();
        assertThat(evaluations.get(1).getReferenceSolution()).isNull();
        assertThat(evaluations.get(1).getSolutionVerified()).isNull();
        assertThat(evaluations.get(1).getAnswer()).isEqualTo("two");
    }

    @Test
    void aQuestionWithoutTestsOrReferenceIsStoredAsUnverified() {
        List<AnswerEvaluation> evaluations = record(List.of(question("Sum", null, null), question("Max", "r", null)));

        assertThat(evaluations.getFirst().getReferenceSolution()).isNull();
        assertThat(evaluations.getFirst().getSolutionVerified()).isFalse();
    }
}
