package interviewer.inw.assessment;

import interviewer.inw.assessment.AssessmentController.AssessmentView;
import interviewer.inw.grading.GradingService;
import interviewer.inw.llm.LlmClient;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpSession;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.function.BiPredicate;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.SynchronousQueue;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * What the browser receives for an assessment built from the bank: the whole path from the job to the start response,
 * with a pick that carries secrets in every hidden field.
 */
class BankAssessmentViewTest {

    private static final Instant NOW = Instant.parse("2026-12-20T10:00:00Z");
    private static final String SECRET = "SECRET-DO-NOT-SHOW";

    @Test
    void hiddenDataOfABankAssessmentNeverReachesTheBrowser() throws Exception {
        List<GeneratedAssessment.MultipleChoiceQuestion> mc = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            mc.add(new GeneratedAssessment.MultipleChoiceQuestion("Topic " + i, null, null, "Question " + i + "?",
                    List.of("A", "B", "C", "D"), 2, SECRET + " explanation"));
        }
        List<GeneratedAssessment.CodingQuestion> coding = List.of(new GeneratedAssessment.CodingQuestion("Sum",
                "Medium", "Add.", List.of("a", "b"), List.of(new GeneratedAssessment.Example("1\n2", "3")), "small",
                "class Solution { }", SECRET + " harness", SECRET + " reference",
                List.of(new GeneratedAssessment.TestCase(SECRET + " input", SECRET + " output"))));
        BankPick pick = new BankPick(new GeneratedAssessment(mc, coding),
                List.of(new QuestionRef("MC", 4242), new QuestionRef("CODING", 4343)), 0);
        List<String> marked = new ArrayList<>();
        QuestionSource source = new QuestionSource() {
            @Override
            public Optional<BankPick> pickFull(Seniority level, String username) {
                return Optional.of(pick);
            }

            @Override
            public void markServed(String username, List<QuestionRef> refs) {
                marked.add(username + refs);
            }
        };
        MutableClock clock = new MutableClock(NOW);
        ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new SynchronousQueue<>());
        try {
            GenerationJobs jobs = new GenerationJobs(mock(AssessmentGenerator.class), mock(LlmClient.class),
                    mock(GradingService.class), clock, executor, source, true);
            AssessmentController controller = new AssessmentController(jobs, null, mock(GradingService.class), clock,
                    new TimeLimits(1.0));
            MockHttpSession session = new MockHttpSession();
            String jobId = jobs.start(Seniority.MID, "alice", null).status().jobId();
            session.setAttribute(GenerationController.SESSION_KEY, jobId);

            String statusJson = JsonMapper.builder().build().writeValueAsString(jobs.status(jobs.find(jobId)
                    .orElseThrow()));
            ResponseEntity<?> response = controller.start(session);

            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(response.getBody()).isInstanceOf(AssessmentView.class);
            String viewJson = JsonMapper.builder().build().writeValueAsString(response.getBody());
            for (String json : List.of(viewJson, statusJson)) {
                assertThat(json).doesNotContain(SECRET)
                        .doesNotContain("harness").doesNotContain("referenceSolution").doesNotContain("testCases")
                        .doesNotContain("correctOptionIndex").doesNotContain("explanation").doesNotContain("pattern")
                        .doesNotContain("refs").doesNotContain("bankId").doesNotContain("QuestionRef");
            }
            assertThat(viewJson).contains("Question 0?").contains("hasTests");
            assertThat(marked).containsExactly("alice[QuestionRef[type=MC, id=4242], QuestionRef[type=CODING, id=4343]]");
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void hiddenDataOfAHybridAssessmentNeverReachesTheBrowser() throws Exception {
        List<GeneratedAssessment.MultipleChoiceQuestion> bankMc = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            bankMc.add(new GeneratedAssessment.MultipleChoiceQuestion("Topic " + i, null, null, "Question " + i + "?",
                    List.of("A", "B", "C", "D"), 2, SECRET + " explanation"));
        }
        BankGroups bank = new BankGroups(Set.of(AssessmentPart.STORY, AssessmentPart.CODE, AssessmentPart.CONCEPT),
                bankMc.subList(0, 3), bankMc.subList(3, 6), bankMc.subList(6, 10), List.of(),
                List.of(new QuestionRef("MC", 4242)), 0);
        GeneratedAssessment.CodingQuestion live = new GeneratedAssessment.CodingQuestion("Sum", "Medium", "Add.",
                List.of("a", "b"), List.of(new GeneratedAssessment.Example("1\n2", "3")), "small",
                "class Solution { }", SECRET + " harness", SECRET + " reference",
                List.of(new GeneratedAssessment.TestCase(SECRET + " input", SECRET + " output")));
        QuestionSource source = new QuestionSource() {
            @Override
            public Optional<BankPick> pickFull(Seniority level, String username) {
                return Optional.empty();
            }

            @Override
            public Optional<BankGroups> pickGroups(Seniority level, String username,
                                                   BiPredicate<Set<AssessmentPart>, Set<String>> plannable) {
                return Optional.of(bank);
            }

            @Override
            public void markServed(String username, List<QuestionRef> refs) {
            }
        };
        AssessmentGenerator generator = new AssessmentGenerator(null, null, false) {
            @Override
            GeneratedParts generateParts(Seniority seniority, QuestionPlan plan, Set<AssessmentPart> parts,
                                         GenerationProgress progress) {
                return new GeneratedParts(List.of(), List.of(), List.of(), List.of(live, live));
            }
        };
        MutableClock clock = new MutableClock(NOW);
        ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(1));
        try {
            GenerationJobs jobs = new GenerationJobs(generator, mock(LlmClient.class), mock(GradingService.class),
                    clock, executor, source, true);
            AssessmentController controller = new AssessmentController(jobs, null, mock(GradingService.class), clock,
                    new TimeLimits(1.0));
            MockHttpSession session = new MockHttpSession();
            String jobId = jobs.start(Seniority.MID, "alice", null).status().jobId();
            session.setAttribute(GenerationController.SESSION_KEY, jobId);
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (jobs.status(jobs.find(jobId).orElseThrow()).status() != GenerationJob.Status.DONE
                    && System.nanoTime() < until) {
                Thread.onSpinWait();
            }

            String statusJson = JsonMapper.builder().build().writeValueAsString(jobs.status(jobs.find(jobId)
                    .orElseThrow()));
            ResponseEntity<?> response = controller.start(session);

            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
            String viewJson = JsonMapper.builder().build().writeValueAsString(response.getBody());
            for (String json : List.of(viewJson, statusJson)) {
                assertThat(json).doesNotContain(SECRET)
                        .doesNotContain("harness").doesNotContain("referenceSolution").doesNotContain("testCases")
                        .doesNotContain("correctOptionIndex").doesNotContain("explanation").doesNotContain("pattern")
                        .doesNotContain("refs").doesNotContain("bankId").doesNotContain("QuestionRef");
            }
            assertThat(statusJson).contains("\"source\":\"MIXED\"");
            assertThat(viewJson).contains("Question 0?").contains("hasTests");
        } finally {
            executor.shutdownNow();
        }
    }
}
