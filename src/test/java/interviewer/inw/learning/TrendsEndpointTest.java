package interviewer.inw.learning;

import interviewer.inw.assessment.Seniority;
import interviewer.inw.user.User;
import interviewer.inw.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * The progress endpoint and the results list limit through the real controller, JPQL and an in-memory H2 database:
 * the projection queries, owner isolation, no-store, the JSON shape, the 100-result cap, and results without graded
 * answers. No server is started and no model is called.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:trends;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect"
})
class TrendsEndpointTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Instant T0 = Instant.parse("2026-01-01T10:00:00Z");

    @Autowired
    private WebApplicationContext context;
    @Autowired
    private UserRepository users;
    @Autowired
    private AssessmentResultRepository results;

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

    private AssessmentResult save(String username, Instant completedAt, int correct, List<String> topics,
                                  boolean topicsCorrect, AnswerEvaluation... evaluations) {
        AssessmentResult result = new AssessmentResult(users.findByUsername(username).orElseThrow(), Seniority.MID,
                correct, 10, completedAt);
        result.setTimeUsed(new SectionSeconds(900, null, 1200));
        for (int i = 0; i < topics.size(); i++) {
            result.addAttempt(new QuestionAttempt(i + 1, topics.get(i), null, null, "Secret question?", "b", "a",
                    topicsCorrect, "Secret explanation.", null));
        }
        for (AnswerEvaluation evaluation : evaluations) {
            result.addEvaluation(evaluation);
        }
        return results.save(result);
    }

    private static AnswerEvaluation done(AnswerType type, int score) {
        AnswerEvaluation evaluation = new AnswerEvaluation(type, "my private answer");
        evaluation.complete(score, "Private feedback.", T0);
        return evaluation;
    }

    private MvcResult call(String url, String username) throws Exception {
        return mvc.perform(get(url).with(user(username))).andReturn();
    }

    private JsonNode json(String url, String username) throws Exception {
        MvcResult result = call(url, username);
        assertThat(result.getResponse().getStatus()).as(url).isEqualTo(200);
        assertThat(result.getResponse().getHeader("Cache-Control")).as(url).contains("no-store");
        return JSON.readTree(result.getResponse().getContentAsString());
    }

    @Test
    void anAnonymousRequestIsRefused() throws Exception {
        assertThat(mvc.perform(get("/api/learning/trends")).andReturn().getResponse().getStatus()).isEqualTo(401);
    }

    @Test
    void aUserWithoutResultsGetsEmptyListsAndNullAverages() throws Exception {
        JsonNode body = json("/api/learning/trends", "ada");

        assertThat(body.get("assessments").isArray()).isTrue();
        assertThat(body.get("assessments")).isEmpty();
        assertThat(body.get("topics").isArray()).isTrue();
        assertThat(body.get("topics")).isEmpty();
        assertThat(body.get("averageSeconds").get("multipleChoice").isNull()).isTrue();
        assertThat(body.get("averageSeconds").get("codeReview").isNull()).isTrue();
        assertThat(body.get("averageSeconds").get("design").isNull()).isTrue();
    }

    @Test
    void theJsonHasTheContractFieldsOldestFirstAndNoQuestionOrAnswerText() throws Exception {
        AssessmentResult newer = save("ada", T0.plusSeconds(3600), 8, List.of("Concurrency"), true,
                done(AnswerType.CODE_REVIEW, 100), new AnswerEvaluation(AnswerType.DESIGN, "pending"));
        AssessmentResult older = save("ada", T0, 7, List.of("Concurrency", "Streams"), false,
                done(AnswerType.CODE_REVIEW, 70), done(AnswerType.DESIGN, 50));

        JsonNode body = json("/api/learning/trends", "ada");

        JsonNode list = body.get("assessments");
        assertThat(list).extracting(n -> n.get("resultId").asLong()).containsExactly(older.getId(), newer.getId());
        JsonNode first = list.get(0);
        assertThat(first.get("completedAt").asString()).isEqualTo("2026-01-01T10:00:00Z");
        assertThat(first.get("level").asString()).isEqualTo("MID");
        assertThat(first.get("mcCorrect").asInt()).isEqualTo(7);
        assertThat(first.get("mcTotal").asInt()).isEqualTo(10);
        assertThat(first.get("mcPoints").asInt()).isEqualTo(28);
        assertThat(first.get("reviewPoints").asInt()).isEqualTo(21);
        assertThat(first.get("designPoints").asInt()).isEqualTo(15);
        assertThat(first.get("totalPoints").asInt()).isEqualTo(64);
        assertThat(first.get("seconds").get("multipleChoice").asInt()).isEqualTo(900);
        assertThat(first.get("seconds").get("codeReview").isNull()).isTrue();
        assertThat(first.get("seconds").get("design").asInt()).isEqualTo(1200);
        assertThat(list.get(1).get("designPoints").isNull()).isTrue();
        assertThat(list.get(1).get("totalPoints").isNull()).isTrue();
        assertThat(body.get("averageSeconds").get("multipleChoice").asInt()).isEqualTo(900);
        assertThat(body.get("averageSeconds").get("codeReview").isNull()).isTrue();

        JsonNode topics = body.get("topics");
        assertThat(topics).extracting(t -> t.get("topic").asString()).containsExactly("Streams", "Concurrency");
        JsonNode concurrency = topics.get(1);
        assertThat(concurrency.get("attempts").asInt()).isEqualTo(2);
        assertThat(concurrency.get("accuracy").asInt()).isEqualTo(50);
        assertThat(concurrency.get("earlierAccuracy").isNull()).isTrue();
        assertThat(concurrency.get("recentAccuracy").isNull()).isTrue();
        assertThat(concurrency.get("trend").asString()).isEqualTo("NONE");
        assertThat(concurrency.get("series")).extracting(p -> p.get("percent").asInt()).containsExactly(0, 50);
        assertThat(concurrency.get("series").get(0).get("resultId").asLong()).isEqualTo(older.getId());

        assertThat(body.toString()).doesNotContain("Secret").doesNotContain("private").doesNotContain("Private");
    }

    @Test
    void aUserSeesOnlyTheirOwnData() throws Exception {
        save("ada", T0, 7, List.of("Concurrency"), true, done(AnswerType.CODE_REVIEW, 100));
        save("eve", T0.plusSeconds(10), 1, List.of("Secrets"), false, done(AnswerType.CODE_REVIEW, 0));
        save("eve", T0.plusSeconds(20), 2, List.of("Secrets"), false);

        JsonNode ada = json("/api/learning/trends", "ada");
        JsonNode eve = json("/api/learning/trends", "eve");

        assertThat(ada.get("assessments")).hasSize(1);
        assertThat(ada.get("topics")).extracting(t -> t.get("topic").asString()).containsExactly("Concurrency");
        assertThat(eve.get("assessments")).hasSize(2);
        assertThat(eve.get("topics")).extracting(t -> t.get("topic").asString()).containsExactly("Secrets");
        assertThat(eve.get("topics").get(0).get("attempts").asInt()).isEqualTo(2);
    }

    @Test
    void aTopicNeedsEightAttemptsForATrendThroughTheDatabaseToo() throws Exception {
        for (int i = 0; i < 8; i++) {
            save("ada", T0.plusSeconds(i), 5, List.of("Streams"), i >= 3);
        }

        JsonNode topic = json("/api/learning/trends", "ada").get("topics").get(0);

        assertThat(topic.get("attempts").asInt()).isEqualTo(8);
        assertThat(topic.get("trend").asString()).isEqualTo("UP");
        assertThat(topic.get("earlierAccuracy").asInt()).isEqualTo(0);
        assertThat(topic.get("recentAccuracy").asInt()).isEqualTo(100);
        assertThat(topic.get("series")).hasSize(8);
    }

    @Test
    void theListHoldsTheNewestHundredResultsNewestFirstWithTheIdTieBreak() throws Exception {
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < 105; i++) {
            // The last three share a timestamp: the higher id must come first.
            Instant at = i >= 102 ? T0.plusSeconds(102) : T0.plusSeconds(i);
            ids.add(save("ada", at, 5, List.of(), true, done(AnswerType.CODE_REVIEW, 100),
                    done(AnswerType.DESIGN, 100)).getId());
        }

        JsonNode list = json("/api/learning/results", "ada");

        assertThat(list).hasSize(100);
        assertThat(list).extracting(n -> n.get("id").asLong()).startsWith(ids.get(104), ids.get(103), ids.get(102),
                ids.get(101));
        assertThat(list.get(99).get("id").asLong()).isEqualTo(ids.get(5));
        assertThat(list.get(0).get("parts")).hasSize(2);
        assertThat(list.get(0).get("totalPoints").asInt()).isEqualTo(20 + 60);
    }

    @Test
    void aResultWithoutEvaluationRowsOrOnlyAClassicOneHasNoPartsAndFourPointsPerQuestion() throws Exception {
        AssessmentResult none = save("ada", T0, 7, List.of(), true);
        AssessmentResult classic = save("ada", T0.plusSeconds(60), 7, List.of(), true,
                new AnswerEvaluation(AnswerType.CLASSIC, "classic answer"));

        JsonNode list = json("/api/learning/results", "ada");

        for (JsonNode item : list) {
            assertThat(item.get("id").asLong()).isIn(none.getId(), classic.getId());
            assertThat(item.get("parts")).isEmpty();
            assertThat(item.get("multipleChoicePoints").asInt()).isEqualTo(28);
            assertThat(item.get("multipleChoiceMaxPoints").asInt()).isEqualTo(40);
            assertThat(item.get("maxPoints").asInt()).isEqualTo(40);
            assertThat(item.get("totalPoints").isNull()).isTrue();
        }
        JsonNode trends = json("/api/learning/trends", "ada").get("assessments");
        assertThat(trends).hasSize(2);
        assertThat(trends.get(0).get("mcPoints").asInt()).isEqualTo(28);
        assertThat(trends.get(1).get("mcPoints").asInt()).isEqualTo(28);
        assertThat(trends.get(1).get("totalPoints").isNull()).isTrue();
    }
}
