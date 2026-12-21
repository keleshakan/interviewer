package interviewer.inw.assessment;

import interviewer.inw.assessment.AssessmentController.AssessmentView;
import interviewer.inw.grading.GradingService;
import interviewer.inw.llm.LlmClient;
import interviewer.inw.user.UserService;
import interviewer.inw.user.UserSettings;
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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * What the browser receives for an assessment built from the bank: the whole path from the job to the start response,
 * with a pick that carries secrets in every hidden field.
 */
class BankAssessmentViewTest {

    private static final Instant NOW = Instant.parse("2026-12-20T10:00:00Z");
    private static final String SECRET = "SECRET-DO-NOT-SHOW";

    /** A code review and a design question with secrets in their hidden parts. */
    private static GeneratedAssessment.CodeReviewQuestion review() {
        return new GeneratedAssessment.CodeReviewQuestion("Spring & Hibernate", "Order lookup", "Review it.",
                "class OrderService { }", List.of(new GeneratedAssessment.ReviewIssue("SECURITY", "OrderService",
                        SECRET + " issue", SECRET + " fix")));
    }

    private static GeneratedAssessment.DesignQuestion design() {
        return new GeneratedAssessment.DesignQuestion("System Design", "URL shortener", "Design it.",
                List.of("Short links"), List.of(new GeneratedAssessment.RubricItem(SECRET + " rubric", 3)));
    }

    private static UserService timedUser() {
        UserService users = mock(UserService.class);
        when(users.settings(any())).thenReturn(new UserSettings(true));
        return users;
    }

    @Test
    void hiddenDataOfABankAssessmentNeverReachesTheBrowser() throws Exception {
        List<GeneratedAssessment.MultipleChoiceQuestion> mc = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            mc.add(new GeneratedAssessment.MultipleChoiceQuestion("Topic " + i, null, null, "Question " + i + "?",
                    List.of("A", "B", "C", "D"), 2, SECRET + " explanation"));
        }
        BankPick pick = new BankPick(new GeneratedAssessment(mc, review(), design()),
                List.of(new QuestionRef("MC", 4242), new QuestionRef("MC", 4343)), 0);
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
                    new TimeLimits(1.0), timedUser());
            MockHttpSession session = new MockHttpSession();
            String jobId = jobs.start(Seniority.MID, "alice", null).status().jobId();
            session.setAttribute(GenerationController.SESSION_KEY, jobId);

            String statusJson = JsonMapper.builder().build().writeValueAsString(jobs.status(jobs.find(jobId)
                    .orElseThrow()));
            ResponseEntity<?> response = controller.start(session, () -> "alice");

            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(response.getBody()).isInstanceOf(AssessmentView.class);
            String viewJson = JsonMapper.builder().build().writeValueAsString(response.getBody());
            for (String json : List.of(viewJson, statusJson)) {
                assertThat(json).doesNotContain(SECRET)
                        .doesNotContain("issues").doesNotContain("rubric").doesNotContain("\"fix\"")
                        .doesNotContain("correctOptionIndex").doesNotContain("explanation").doesNotContain("pattern")
                        .doesNotContain("refs").doesNotContain("bankId").doesNotContain("QuestionRef");
            }
            assertThat(viewJson).contains("Question 0?").contains("Order lookup").contains("Short links");
            assertThat(marked).containsExactly("alice[QuestionRef[type=MC, id=4242], QuestionRef[type=MC, id=4343]]");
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
                bankMc.subList(0, 3), bankMc.subList(3, 6), bankMc.subList(6, 10), null, null,
                List.of(new QuestionRef("MC", 4242)), 0);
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
                return new GeneratedParts(List.of(), List.of(), List.of(), review(), design());
            }
        };
        MutableClock clock = new MutableClock(NOW);
        ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(1));
        try {
            GenerationJobs jobs = new GenerationJobs(generator, mock(LlmClient.class), mock(GradingService.class),
                    clock, executor, source, true);
            AssessmentController controller = new AssessmentController(jobs, null, mock(GradingService.class), clock,
                    new TimeLimits(1.0), timedUser());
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
            ResponseEntity<?> response = controller.start(session, () -> "alice");

            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
            String viewJson = JsonMapper.builder().build().writeValueAsString(response.getBody());
            for (String json : List.of(viewJson, statusJson)) {
                assertThat(json).doesNotContain(SECRET)
                        .doesNotContain("issues").doesNotContain("rubric").doesNotContain("\"fix\"")
                        .doesNotContain("correctOptionIndex").doesNotContain("explanation").doesNotContain("pattern")
                        .doesNotContain("refs").doesNotContain("bankId").doesNotContain("QuestionRef");
            }
            assertThat(statusJson).contains("\"source\":\"MIXED\"");
            assertThat(viewJson).contains("Question 0?").contains("class OrderService");
        } finally {
            executor.shutdownNow();
        }
    }
}
