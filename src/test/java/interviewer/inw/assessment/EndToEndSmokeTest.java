package interviewer.inw.assessment;

import interviewer.inw.assessment.AssessmentGenerator.LlmCodeQuestion;
import interviewer.inw.assessment.AssessmentGenerator.LlmCodeReview;
import interviewer.inw.assessment.AssessmentGenerator.LlmConceptQuestion;
import interviewer.inw.assessment.AssessmentGenerator.LlmDesign;
import interviewer.inw.assessment.AssessmentGenerator.LlmMultipleChoiceSet;
import interviewer.inw.assessment.AssessmentGenerator.LlmReviewIssue;
import interviewer.inw.assessment.AssessmentGenerator.LlmRubricItem;
import interviewer.inw.assessment.AssessmentGenerator.LlmStory;
import interviewer.inw.assessment.AssessmentGenerator.LlmStoryQuestion;
import interviewer.inw.assessment.AssessmentGenerator.LlmWrongAnswer;
import interviewer.inw.llm.LlmClient;
import interviewer.inw.llm.LlmException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * The whole candidate flow through the real controllers, services, security chain and an in-memory H2 database, with
 * a fake model: register, log in, prepare an assessment live, start it, answer, submit, wait for the grading and open
 * the details of the code review and the design answer as the owner and as another user.
 *
 * Nothing starts a server and no real model call is made: the {@link LlmClient} bean is replaced by a fake.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:e2e-smoke;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect",
        "assessment.use-bank=false",
        "assessment.review.enabled=false"
})
@Import(EndToEndSmokeTest.FakeModel.class)
class EndToEndSmokeTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String REVIEW_ISSUE = "Refunds twice.";
    private static final String RUBRIC_POINT = "Point 3";
    private static final String CANDIDATE_REVIEW = "SQL injection in findByName, bind the parameter.";
    private static final String CANDIDATE_DESIGN = "Use a hash of the id and a cache.";

    @Autowired
    private WebApplicationContext context;
    @Autowired
    private FakeModel.Fake fake;

    @BeforeEach
    void resetTheFake() {
        fake.graded().clear();
        fake.holdGrading = null;
        fake.failGrading = false;
    }

    @Test
    void theWholeFlowWorksAndOnlyTheOwnerOpensTheDetails() throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        MockHttpSession ada = new MockHttpSession();
        MockHttpSession eve = new MockHttpSession();

        // Not logged in: 401, nothing is reachable.
        assertThat(mvc.perform(post("/api/assessment/generation?level=mid")).andReturn().getResponse().getStatus())
                .isEqualTo(401);

        register(mvc, "ada");
        register(mvc, "eve");
        login(mvc, "ada", ada);
        login(mvc, "eve", eve);

        // Generation job (live path with the fake model): 202, then polled until DONE.
        MvcResult created = mvc.perform(post("/api/assessment/generation?level=mid").session(ada)).andReturn();
        assertThat(created.getResponse().getStatus()).isEqualTo(202);
        JsonNode status = awaitStatus(mvc, ada, "DONE");
        assertThat(status.get("source").asString()).isEqualTo("GENERATED");
        // The status never carries questions.
        assertNoSecrets(created.getResponse().getContentAsString(), status.toString());

        // Start: the candidate-facing view holds ten questions and no key, explanation, issue or rubric.
        MvcResult started = mvc.perform(post("/api/assessment/start").session(ada)).andReturn();
        assertThat(started.getResponse().getStatus()).isEqualTo(200);
        String startedJson = started.getResponse().getContentAsString();
        JsonNode view = JSON.readTree(startedJson);
        assertThat(view.get("multipleChoiceQuestions")).hasSize(10);
        assertNoSecrets(startedJson);
        assertThat(startedJson).doesNotContain("correctOptionIndex").doesNotContain("explanation");
        String assessmentId = view.get("id").asString();

        // A second start has nothing to hand out any more.
        assertThat(mvc.perform(post("/api/assessment/start").session(ada)).andReturn().getResponse().getStatus())
                .isEqualTo(404);

        // Answer: multiple choice, then the code review, then submit the design.
        List<Integer> answers = Collections.nCopies(10, 0);
        assertThat(send(mvc, ada, "/api/assessment/advance",
                Map.of("assessmentId", assessmentId, "section", "mc", "multipleChoiceAnswers", answers)).getStatus())
                .isEqualTo(200);
        assertThat(send(mvc, ada, "/api/assessment/advance",
                Map.of("assessmentId", assessmentId, "section", "review", "reviewAnswer", CANDIDATE_REVIEW))
                .getStatus()).isEqualTo(200);
        var submitted = send(mvc, ada, "/api/assessment/submit",
                Map.of("assessmentId", assessmentId, "designAnswer", CANDIDATE_DESIGN));
        assertThat(submitted.getStatus()).isEqualTo(200);
        JsonNode result = JSON.readTree(submitted.getContentAsString());
        long resultId = result.get("resultId").asLong();
        assertThat(result.get("totalCount").asInt()).isEqualTo(10);
        assertThat(result.get("correctCount").asInt()).isBetween(0, 10);
        assertThat(result.get("multipleChoiceResults")).hasSize(10);

        // Submitting again finds no active assessment: the result is recorded once.
        assertThat(send(mvc, ada, "/api/assessment/submit",
                Map.of("assessmentId", assessmentId, "designAnswer", "again")).getStatus()).isEqualTo(409);

        // Evaluation after the fake grading.
        JsonNode evaluation = awaitEvaluation(mvc, ada, resultId);
        assertThat(evaluation.get("totalPoints").isNull()).isFalse();
        assertThat(evaluation.get("parts")).hasSize(2);
        assertThat(evaluation.get("parts").get(0).get("key").asString()).isEqualTo("review");
        assertThat(evaluation.get("parts").get(1).get("key").asString()).isEqualTo("design");
        assertThat(fake.graded()).containsExactlyInAnyOrder("code_review_grade", "design_grade");

        // The owner opens both details; the planted issue and rubric are shown only now, after grading.
        var review = mvc.perform(get("/api/assessment/results/" + resultId + "/review/review").session(ada))
                .andReturn().getResponse();
        assertThat(review.getStatus()).isEqualTo(200);
        assertThat(review.getHeader("Cache-Control")).contains("no-store");
        JsonNode reviewJson = JSON.readTree(review.getContentAsString());
        assertThat(reviewJson.get("status").asString()).isEqualTo("DONE");
        assertThat(reviewJson.get("answer").asString()).isEqualTo(CANDIDATE_REVIEW);
        assertThat(reviewJson.get("items")).hasSize(2);
        assertThat(review.getContentAsString()).contains(REVIEW_ISSUE);
        var design = mvc.perform(get("/api/assessment/results/" + resultId + "/review/design").session(ada))
                .andReturn().getResponse();
        assertThat(design.getStatus()).isEqualTo(200);
        assertThat(design.getContentAsString()).contains(RUBRIC_POINT).contains(CANDIDATE_DESIGN);

        // Another user gets 404 everywhere, also for the evaluation; an unknown key is 404 for the owner too.
        assertThat(mvc.perform(get("/api/assessment/results/" + resultId + "/review/review").session(eve))
                .andReturn().getResponse().getStatus()).isEqualTo(404);
        assertThat(mvc.perform(get("/api/assessment/results/" + resultId + "/review/design").session(eve))
                .andReturn().getResponse().getStatus()).isEqualTo(404);
        assertThat(mvc.perform(get("/api/assessment/results/" + resultId + "/evaluation").session(eve))
                .andReturn().getResponse().getStatus()).isEqualTo(404);
        assertThat(mvc.perform(get("/api/assessment/results/" + resultId + "/review/coding").session(ada))
                .andReturn().getResponse().getStatus()).isEqualTo(404);
        // An unknown id and a logged-out caller.
        assertThat(mvc.perform(get("/api/assessment/results/987654/review/review").session(ada))
                .andReturn().getResponse().getStatus()).isEqualTo(404);
        assertThat(mvc.perform(get("/api/assessment/results/" + resultId + "/review/review"))
                .andReturn().getResponse().getStatus()).isEqualTo(401);
    }

    @Test
    void everyApiPathRefusesAnonymousCallers() throws Exception {
        MockMvc mvc = mvc();
        for (String path : List.of("/api/assessment/generation", "/api/assessment/time-limits",
                "/api/assessment/results/1/evaluation", "/api/assessment/results/1/review/review")) {
            assertThat(mvc.perform(get(path)).andReturn().getResponse().getStatus()).as(path).isEqualTo(401);
        }
        assertThat(send(mvc, null, "/api/assessment/start", Map.of()).getStatus()).isEqualTo(401);
        assertThat(send(mvc, null, "/api/assessment/submit", Map.of("assessmentId", "x")).getStatus())
                .isEqualTo(401);
    }

    @Test
    void badLoginsAndRegistrationsAreRefusedWithoutCreatingAnything() throws Exception {
        MockMvc mvc = mvc();
        register(mvc, "frank");
        assertThat(send(mvc, null, "/api/auth/register",
                Map.of("username", "frank", "password", "x", "confirmPassword", "x")).getStatus()).isEqualTo(400);
        assertThat(send(mvc, null, "/api/auth/register",
                Map.of("username", "gina", "password", "a", "confirmPassword", "b")).getStatus()).isEqualTo(400);
        assertThat(send(mvc, new MockHttpSession(), "/api/auth/login",
                Map.of("username", "frank", "password", "wrong")).getStatus()).isEqualTo(401);
        assertThat(send(mvc, new MockHttpSession(), "/api/auth/login",
                Map.of("username", "gina", "password", "a")).getStatus()).isEqualTo(401);
    }

    @Test
    void twoUsersNeverSeeEachOthersJobOrAssessment() throws Exception {
        MockMvc mvc = mvc();
        MockHttpSession hal = signedIn(mvc, "hal");
        MockHttpSession ivy = signedIn(mvc, "ivy");
        assertThat(mvc.perform(post("/api/assessment/generation?level=junior").session(hal)).andReturn()
                .getResponse().getStatus()).isEqualTo(202);
        awaitStatus(mvc, hal, "DONE");

        // Ivy has no job of her own: not hal's, and she cannot start hal's assessment.
        assertThat(mvc.perform(get("/api/assessment/generation").session(ivy)).andReturn().getResponse()
                .getStatus()).isEqualTo(404);
        assertThat(mvc.perform(post("/api/assessment/start").session(ivy)).andReturn().getResponse().getStatus())
                .isEqualTo(404);
        JsonNode view = JSON.readTree(mvc.perform(post("/api/assessment/start").session(hal)).andReturn()
                .getResponse().getContentAsString());
        // An assessment id from another session is not an active assessment.
        assertThat(send(mvc, ivy, "/api/assessment/submit",
                Map.of("assessmentId", view.get("id").asString(), "designAnswer", "x")).getStatus()).isEqualTo(409);
        // Order is enforced: the design cannot be submitted before the earlier sections end.
        assertThat(send(mvc, hal, "/api/assessment/submit",
                Map.of("assessmentId", view.get("id").asString(), "designAnswer", "x")).getStatus()).isEqualTo(409);
        // Ending a section that is not the current one is refused.
        assertThat(send(mvc, hal, "/api/assessment/advance",
                Map.of("assessmentId", view.get("id").asString(), "section", "review", "reviewAnswer", "x"))
                .getStatus()).isEqualTo(409);
    }

    @Test
    void aFailedGradingIsShownAsFailedAndAPendingOneIsHeldBack() throws Exception {
        MockMvc mvc = mvc();
        MockHttpSession jon = signedIn(mvc, "jon");
        CountDownLatch release = new CountDownLatch(1);
        fake.holdGrading = release;
        fake.failGrading = true;
        long resultId;
        try {
            resultId = playToSubmission(mvc, jon);

            // While the model is busy: the question and its key stay hidden, the details are 409, not 200.
            var pending = mvc.perform(get("/api/assessment/results/" + resultId + "/evaluation").session(jon))
                    .andReturn().getResponse();
            assertThat(pending.getStatus()).isEqualTo(200);
            JsonNode evaluation = JSON.readTree(pending.getContentAsString());
            assertThat(evaluation.get("totalPoints").isNull()).isTrue();
            for (JsonNode part : evaluation.get("parts")) {
                assertThat(part.get("status").asString()).isEqualTo("PENDING");
                assertThat(part.get("question").isNull()).isTrue();
            }
            assertNoSecrets(pending.getContentAsString());
            var early = mvc.perform(get("/api/assessment/results/" + resultId + "/review/review").session(jon))
                    .andReturn().getResponse();
            assertThat(early.getStatus()).isEqualTo(409);
            assertNoSecrets(early.getContentAsString());
        } finally {
            release.countDown();
        }

        // The model fails: both answers end FAILED, no total, and the details still open.
        JsonNode done = awaitEvaluation(mvc, jon, resultId);
        for (JsonNode part : done.get("parts")) {
            assertThat(part.get("status").asString()).isEqualTo("FAILED");
        }
        assertThat(done.get("totalPoints").isNull()).isTrue();
        var failed = mvc.perform(get("/api/assessment/results/" + resultId + "/review/design").session(jon))
                .andReturn().getResponse();
        assertThat(failed.getStatus()).isEqualTo(200);
        assertThat(JSON.readTree(failed.getContentAsString()).get("status").asString()).isEqualTo("FAILED");
    }

    // --- helpers ---

    private MockMvc mvc() {
        return MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    private static MockHttpSession signedIn(MockMvc mvc, String name) throws Exception {
        MockHttpSession session = new MockHttpSession();
        register(mvc, name);
        login(mvc, name, session);
        return session;
    }

    /** Prepares, starts, answers and submits an assessment; returns the result id. */
    private static long playToSubmission(MockMvc mvc, MockHttpSession session) throws Exception {
        assertThat(mvc.perform(post("/api/assessment/generation?level=mid").session(session)).andReturn()
                .getResponse().getStatus()).isEqualTo(202);
        awaitStatus(mvc, session, "DONE");
        String id = JSON.readTree(mvc.perform(post("/api/assessment/start").session(session)).andReturn()
                .getResponse().getContentAsString()).get("id").asString();
        send(mvc, session, "/api/assessment/advance",
                Map.of("assessmentId", id, "section", "mc", "multipleChoiceAnswers", Collections.nCopies(10, 1)));
        send(mvc, session, "/api/assessment/advance",
                Map.of("assessmentId", id, "section", "review", "reviewAnswer", "A review."));
        var submitted = send(mvc, session, "/api/assessment/submit", Map.of("assessmentId", id, "designAnswer", "A design."));
        assertThat(submitted.getStatus()).isEqualTo(200);
        return JSON.readTree(submitted.getContentAsString()).get("resultId").asLong();
    }

    private static void assertNoSecrets(String... bodies) {
        for (String body : bodies) {
            assertThat(body).doesNotContain(REVIEW_ISSUE).doesNotContain("Bind it.").doesNotContain(RUBRIC_POINT)
                    .doesNotContain("Because.").doesNotContain("rubric").doesNotContain("\"fix\"");
        }
    }

    private static void register(MockMvc mvc, String name) throws Exception {
        var response = send(mvc, null, "/api/auth/register",
                Map.of("username", name, "password", "password-" + name, "confirmPassword", "password-" + name));
        assertThat(response.getStatus()).isEqualTo(200);
    }

    private static void login(MockMvc mvc, String name, MockHttpSession session) throws Exception {
        var response = send(mvc, session, "/api/auth/login", Map.of("username", name, "password", "password-" + name));
        assertThat(response.getStatus()).isEqualTo(200);
    }

    private static org.springframework.mock.web.MockHttpServletResponse send(MockMvc mvc, MockHttpSession session,
                                                                              String path, Object body)
            throws Exception {
        MockHttpServletRequestBuilder request = post(path).contentType("application/json")
                .content(JSON.writeValueAsString(body));
        if (session != null) {
            request.session(session);
        }
        return mvc.perform(request).andReturn().getResponse();
    }

    /** Polls until the job has the wanted status; bounded, no fixed sleep length matters. */
    private static JsonNode awaitStatus(MockMvc mvc, MockHttpSession session, String wanted) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (true) {
            var response = mvc.perform(get("/api/assessment/generation").session(session)).andReturn().getResponse();
            assertThat(response.getStatus()).isEqualTo(200);
            JsonNode status = JSON.readTree(response.getContentAsString());
            if (wanted.equals(status.get("status").asString())) {
                return status;
            }
            assertThat(status.get("status").asString()).as("job state").isIn("QUEUED", "RUNNING");
            assertThat(System.nanoTime()).as("job did not reach " + wanted).isLessThan(deadline);
            Thread.sleep(20);
        }
    }

    private static JsonNode awaitEvaluation(MockMvc mvc, MockHttpSession session, long resultId) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (true) {
            var response = mvc.perform(get("/api/assessment/results/" + resultId + "/evaluation").session(session))
                    .andReturn().getResponse();
            assertThat(response.getStatus()).isEqualTo(200);
            JsonNode evaluation = JSON.readTree(response.getContentAsString());
            boolean pending = false;
            for (JsonNode part : evaluation.get("parts")) {
                pending |= "PENDING".equals(part.get("status").asString());
            }
            if (!pending) {
                return evaluation;
            }
            assertThat(System.nanoTime()).as("grading did not finish").isLessThan(deadline);
            Thread.sleep(20);
        }
    }

    /** Replaces the real {@link LlmClient}: answers every prompt from memory, never starts a process. */
    @TestConfiguration
    static class FakeModel {

        @Bean
        @Primary
        Fake fakeLlmClient() {
            return new Fake();
        }

        static final class Fake extends LlmClient {

            private final List<String> graded = new CopyOnWriteArrayList<>();
            /** A grading call waits for this latch when set; fails when {@code failGrading}. Reset after use. */
            volatile CountDownLatch holdGrading;
            volatile boolean failGrading;

            Fake() {
                super("claude", "test-model", Duration.ofSeconds(1));
            }

            List<String> graded() {
                return graded;
            }

            @Override
            public void checkAvailable() {
            }

            @Override
            public <T> T chat(Prompt prompt, Class<T> type) {
                return type.cast(answer(prompt, type));
            }

            @SuppressWarnings("unchecked")
            private Object answer(Prompt prompt, Class<?> type) {
                switch (prompt.schemaName()) {
                    case "multiple_choice_stories" -> {
                        return new LlmMultipleChoiceSet(List.of(story("S1"), story("S2"), story("S3")), null, null);
                    }
                    case "multiple_choice_code" -> {
                        return new LlmMultipleChoiceSet(null, List.of(code("C1"), code("C2"), code("C3")), null);
                    }
                    case "multiple_choice_concepts" -> {
                        return new LlmMultipleChoiceSet(null, null,
                                List.of(concept("K1"), concept("K2"), concept("K3"), concept("K4")));
                    }
                    case "code_review_question" -> {
                        return new LlmCodeReview("Spring & Hibernate", "Refund service", "You review a refund service.",
                                List.of(new LlmReviewIssue("SECURITY", "findByName", "SQL from input.", "Bind it."),
                                        new LlmReviewIssue("BUG", "refund", REVIEW_ISSUE, "Check the state.")),
                                "class RefundService {\n    void refund() { }\n    List<Order> findByName(String n) { }\n}");
                    }
                    case "design_question" -> {
                        return new LlmDesign("System Design", "URL shortener", "You design a URL shortener.",
                                List.of("Short links", "Many reads", "Expiry"),
                                IntStream.rangeClosed(1, 5).mapToObj(i -> new LlmRubricItem("Point " + i, 2)).toList());
                    }
                    case "code_review_grade", "design_grade" -> {
                        graded.add(prompt.schemaName());
                        CountDownLatch hold = holdGrading;
                        if (hold != null) {
                            try {
                                hold.await(20, TimeUnit.SECONDS);
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                            }
                        }
                        if (failGrading) {
                            throw new LlmException("The model is down.");
                        }
                        Map<String, Object> items = (Map<String, Object>) ((Map<String, Object>) prompt.schema()
                                .get("properties")).get("items");
                        int count = (Integer) items.get("minItems");
                        List<Object> verdicts = new ArrayList<>();
                        for (int i = 0; i < count; i++) {
                            verdicts.add(Map.of("note", "Seen.", "verdict", i % 2 == 0 ? "COVERED" : "PARTIAL"));
                        }
                        return JSON.readValue(JSON.writeValueAsString(
                                Map.of("items", verdicts, "feedback", "Good work.")), type);
                    }
                    default -> throw new AssertionError("Unexpected model call: " + prompt.schemaName());
                }
            }

            private static LlmStoryQuestion story(String id) {
                return new LlmStoryQuestion("Concurrency", "next step",
                        new LlmStory("Setting.", "Situation.", "Details."), "", id + "?", "a cause", "Because.",
                        "correct " + id, wrong(id));
            }

            private static LlmCodeQuestion code(String id) {
                return new LlmCodeQuestion("Java Language", "predict the output",
                        "int x = 1;\nSystem.out.println(x);", id + "?", "the printed output", "Because.",
                        "correct " + id, wrong(id));
            }

            private static LlmConceptQuestion concept(String id) {
                return new LlmConceptQuestion("Collections", "concept check", id + "?", "a statement", "Because.",
                        "correct " + id, wrong(id));
            }

            private static List<LlmWrongAnswer> wrong(String id) {
                return IntStream.rangeClosed(1, 3)
                        .mapToObj(i -> new LlmWrongAnswer("thinks " + i, "wrong " + i + " " + id)).toList();
            }
        }
    }
}
