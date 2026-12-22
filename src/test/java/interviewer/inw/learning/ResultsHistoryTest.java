package interviewer.inw.learning;

import interviewer.inw.assessment.GeneratedAssessment.MultipleChoiceQuestion;
import interviewer.inw.assessment.Seniority;
import interviewer.inw.user.User;
import interviewer.inw.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * The results history through the real controller, service, security chain and an in-memory H2 database (so the
 * JPQL runs on a real database): ordering, owner-only access, no-store, and old rows without saved options. Also the
 * page URLs the single-page app registers for later steps. No server is started and no model is called.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:results-history;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect"
})
class ResultsHistoryTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final List<String> OPTIONS = List.of("alpha", "beta", "gamma", "delta");

    @Autowired
    private WebApplicationContext context;
    @Autowired
    private UserRepository users;
    @Autowired
    private AssessmentResultRepository results;
    @Autowired
    private LearningService learning;
    @Autowired
    private JdbcTemplate jdbc;

    private MockMvc mvc;

    @Autowired
    private ReviewItemRepository reviewItems;

    @BeforeEach
    void cleanDatabase() {
        // Submitting a result now schedules review items, which reference the users.
        reviewItems.deleteAll();
        results.deleteAll();
        users.deleteAll();
        users.save(new User("ada", "x"));
        users.save(new User("eve", "x"));
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    private AssessmentResult save(String username, String completedAt, QuestionAttempt attempt,
                                  AnswerEvaluation... evaluations) {
        User owner = users.findByUsername(username).orElseThrow();
        AssessmentResult result = new AssessmentResult(owner, Seniority.MID, 6, 10, Instant.parse(completedAt));
        result.setTimeUsed(new SectionSeconds(900, null, 1200));
        if (attempt != null) {
            result.addAttempt(attempt);
        }
        for (AnswerEvaluation evaluation : evaluations) {
            result.addEvaluation(evaluation);
        }
        return results.save(result);
    }

    private static QuestionAttempt attempt(String optionsJson) {
        return new QuestionAttempt(1, "Concurrency", null, "int x = 1;", "What prints?", "beta", "alpha", false,
                "Because.", optionsJson);
    }

    private static AnswerEvaluation done(AnswerType type, int score) {
        AnswerEvaluation evaluation = new AnswerEvaluation(type, "my answer");
        evaluation.complete(score, "Fine.", Instant.parse("2026-12-20T10:05:00Z"));
        return evaluation;
    }

    private JsonNode fetch(String url, String username, int status) throws Exception {
        MvcResult result = mvc.perform(get(url).with(user(username))).andReturn();
        assertThat(result.getResponse().getStatus()).as(url).isEqualTo(status);
        assertThat(result.getResponse().getHeader("Cache-Control")).as(url).contains("no-store");
        String body = result.getResponse().getContentAsString();
        return body.isEmpty() ? null : JSON.readTree(body);
    }

    @Test
    void anAnonymousRequestIsRefusedAndAnEmptyHistoryIsAnEmptyList() throws Exception {
        assertThat(mvc.perform(get("/api/learning/results")).andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(mvc.perform(get("/api/learning/results/1")).andReturn().getResponse().getStatus()).isEqualTo(401);

        JsonNode list = fetch("/api/learning/results", "ada", 200);

        assertThat(list.isArray()).isTrue();
        assertThat(list).isEmpty();
    }

    @Test
    void theListIsNewestFirstOnlyTheCallersAndHasTheContractFields() throws Exception {
        AssessmentResult older = save("ada", "2026-12-18T10:00:00Z", null,
                done(AnswerType.CODE_REVIEW, 70), done(AnswerType.DESIGN, 100));
        AssessmentResult newer = save("ada", "2026-12-20T10:00:00Z", null,
                done(AnswerType.CODE_REVIEW, 70), new AnswerEvaluation(AnswerType.DESIGN, "pending one"));
        save("eve", "2026-12-21T10:00:00Z", null);

        JsonNode list = fetch("/api/learning/results", "ada", 200);

        assertThat(list).hasSize(2);
        JsonNode first = list.get(0);
        assertThat(first.get("id").asLong()).isEqualTo(newer.getId());
        assertThat(list.get(1).get("id").asLong()).isEqualTo(older.getId());
        assertThat(first.get("level").asString()).isEqualTo("MID");
        assertThat(first.get("levelLabel").asString()).isEqualTo(Seniority.MID.label());
        assertThat(first.get("completedAt").asString()).isEqualTo("2026-12-20T10:00:00Z");
        assertThat(first.get("correctCount").asInt()).isEqualTo(6);
        assertThat(first.get("totalCount").asInt()).isEqualTo(10);
        assertThat(first.get("multipleChoicePoints").asInt()).isEqualTo(24);
        assertThat(first.get("multipleChoiceMaxPoints").asInt()).isEqualTo(40);
        assertThat(first.get("maxPoints").asInt()).isEqualTo(100);
        assertThat(first.get("totalPoints").isNull()).isTrue();
        assertThat(first.get("parts")).hasSize(2);
        assertThat(first.get("parts").get(0).get("key").asString()).isEqualTo("review");
        assertThat(first.get("parts").get(0).get("status").asString()).isEqualTo("DONE");
        assertThat(first.get("parts").get(0).get("points").asInt()).isEqualTo(21);
        assertThat(first.get("parts").get(0).get("maxPoints").asInt()).isEqualTo(30);
        assertThat(first.get("parts").get(1).get("key").asString()).isEqualTo("design");
        assertThat(first.get("parts").get(1).get("status").asString()).isEqualTo("PENDING");
        assertThat(first.get("parts").get(1).get("points").isNull()).isTrue();
        assertThat(first.get("timeUsed").get("multipleChoice").asInt()).isEqualTo(900);
        assertThat(first.get("timeUsed").get("codeReview").isNull()).isTrue();
        assertThat(first.get("timeUsed").get("design").asInt()).isEqualTo(1200);
        // 24 + 21 + 30 once the design answer is graded: a graded result has a total.
        assertThat(list.get(1).get("totalPoints").asInt()).isEqualTo(24 + 21 + 30);
        // The list holds no question text.
        assertThat(list.toString()).doesNotContain("What prints?").doesNotContain("Because.");
    }

    @Test
    void theDetailHoldsTheQuestionsWithAllOptions() throws Exception {
        AssessmentResult saved = save("ada", "2026-12-20T10:00:00Z", attempt(JSON.writeValueAsString(OPTIONS)),
                done(AnswerType.CODE_REVIEW, 100), done(AnswerType.DESIGN, 100));

        JsonNode detail = fetch("/api/learning/results/" + saved.getId(), "ada", 200);

        assertThat(detail.get("id").asLong()).isEqualTo(saved.getId());
        assertThat(detail.get("totalPoints").asInt()).isEqualTo(24 + 60);
        JsonNode question = detail.get("questions").get(0);
        assertThat(question.get("number").asInt()).isEqualTo(1);
        assertThat(question.get("topic").asString()).isEqualTo("Concurrency");
        assertThat(question.get("scenario").isNull()).isTrue();
        assertThat(question.get("code").asString()).isEqualTo("int x = 1;");
        assertThat(question.get("question").asString()).isEqualTo("What prints?");
        assertThat(question.get("options")).extracting(JsonNode::asString).containsExactlyElementsOf(OPTIONS);
        assertThat(question.get("yourAnswer").asString()).isEqualTo("beta");
        assertThat(question.get("correctAnswer").asString()).isEqualTo("alpha");
        assertThat(question.get("correct").asBoolean()).isFalse();
        assertThat(question.get("explanation").asString()).isEqualTo("Because.");
    }

    @Test
    void anOldRowWithoutOptionsAndABadOptionsTextAreServedWithNullOptions() throws Exception {
        AssessmentResult old = save("ada", "2026-12-20T10:00:00Z", attempt(null));
        AssessmentResult broken = save("ada", "2026-12-21T10:00:00Z", attempt("{not json"));
        AssessmentResult notStrings = save("ada", "2026-12-22T10:00:00Z", attempt("[\"a\", null]"));
        jdbc.update("update question_attempts set options_json = null where result_id = ?", old.getId());

        for (AssessmentResult result : List.of(old, broken, notStrings)) {
            JsonNode question = fetch("/api/learning/results/" + result.getId(), "ada", 200).get("questions").get(0);
            assertThat(question.has("options")).isTrue();
            assertThat(question.get("options").isNull()).isTrue();
            assertThat(question.get("yourAnswer").asString()).isEqualTo("beta");
            assertThat(question.get("correctAnswer").asString()).isEqualTo("alpha");
        }
    }

    @Test
    void anotherUsersResultAndAnUnknownIdAreNotFoundWithNoBody() throws Exception {
        AssessmentResult adas = save("ada", "2026-12-20T10:00:00Z", attempt(null));

        assertThat(fetch("/api/learning/results/" + adas.getId(), "eve", 404)).isNull();
        assertThat(fetch("/api/learning/results/999999", "ada", 404)).isNull();
    }

    @Test
    void anOldCodingResultKeepsItsOldWeights() throws Exception {
        // Two coding answers (2026-12-13 to 2026-12-21): 4 per question, up to 30 each.
        AssessmentResult twoCoding = save("ada", "2026-12-15T10:00:00Z", null,
                done(AnswerType.CODING, 100), done(AnswerType.SECOND_CODING, 50));
        // One coding answer of up to 50, 5 per question.
        AssessmentResult oldest = save("ada", "2026-12-10T10:00:00Z", null, done(AnswerType.CODING, 100));

        JsonNode list = fetch("/api/learning/results", "ada", 200);

        JsonNode two = list.get(0);
        assertThat(two.get("id").asLong()).isEqualTo(twoCoding.getId());
        assertThat(two.get("maxPoints").asInt()).isEqualTo(100);
        assertThat(two.get("multipleChoicePoints").asInt()).isEqualTo(24);
        assertThat(two.get("parts")).extracting(p -> p.get("key").asString()).containsExactly("coding", "coding2");
        assertThat(two.get("totalPoints").asInt()).isEqualTo(24 + 30 + 15);

        JsonNode one = list.get(1);
        assertThat(one.get("id").asLong()).isEqualTo(oldest.getId());
        assertThat(one.get("maxPoints").asInt()).isEqualTo(100);
        assertThat(one.get("multipleChoicePoints").asInt()).isEqualTo(30);
        assertThat(one.get("multipleChoiceMaxPoints").asInt()).isEqualTo(50);
        assertThat(one.get("parts")).hasSize(1);
        assertThat(one.get("parts").get(0).get("key").asString()).isEqualTo("coding");
        assertThat(one.get("parts").get(0).get("maxPoints").asInt()).isEqualTo(50);
        assertThat(one.get("totalPoints").asInt()).isEqualTo(30 + 50);
    }

    @Test
    void recordKeepsTheOptionsInTheOrderShown() {
        MultipleChoiceQuestion q = new MultipleChoiceQuestion("Collections", null, null, "Which?", OPTIONS, 2, "Why.");

        Long id = learning.record("ada", Seniority.JUNIOR, List.of(new GradedQuestion(q, 1, false)), null, "r", null,
                "d", SectionSeconds.NONE, FocusLoss.NONE);

        var detail = learning.result("ada", id).orElseThrow();
        assertThat(detail.questions().getFirst().options()).containsExactlyElementsOf(OPTIONS);
        assertThat(detail.questions().getFirst().correctAnswer()).isEqualTo("gamma");
        assertThat(detail.questions().getFirst().yourAnswer()).isEqualTo("beta");
    }

    @Test
    void theOverviewStillHasNoQuestionText() throws Exception {
        save("ada", "2026-12-20T10:00:00Z", attempt(JSON.writeValueAsString(OPTIONS)),
                done(AnswerType.CODE_REVIEW, 100), done(AnswerType.DESIGN, 100));

        String body = mvc.perform(get("/api/learning").with(user("ada"))).andReturn().getResponse()
                .getContentAsString();

        assertThat(body).contains("Concurrency").doesNotContain("What prints?").doesNotContain("Because.")
                .doesNotContain("alpha").doesNotContain("optionsJson").doesNotContain("options");
    }

    @Test
    void theFourPageUrlsAreServedAsTheAppShellForAnonymousAndSignedInUsers() throws Exception {
        for (String path : List.of("/results", "/results/12", "/progress", "/practice", "/review")) {
            assertThat(mvc.perform(get(path)).andReturn().getResponse().getForwardedUrl())
                    .as("anonymous " + path).isEqualTo("/index.html");
            assertThat(mvc.perform(get(path).with(user("ada"))).andReturn().getResponse().getForwardedUrl())
                    .as("signed in " + path).isEqualTo("/index.html");
        }
    }
}
