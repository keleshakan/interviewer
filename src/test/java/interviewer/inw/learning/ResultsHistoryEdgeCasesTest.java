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
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * Edge cases of the results history that {@link ResultsHistoryTest} does not cover: mixed layouts in one list, equal
 * timestamps, a result with a missing evaluation row, a result without attempts, odd options text and a bad id.
 * Real controller, security chain and in-memory H2; no server, no model call.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:results-history-edge;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect"
})
class ResultsHistoryEdgeCasesTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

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
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    private AssessmentResult save(String completedAt, QuestionAttempt attempt, AnswerEvaluation... evaluations) {
        AssessmentResult result = new AssessmentResult(users.findByUsername("ada").orElseThrow(), Seniority.MID, 5, 10,
                Instant.parse(completedAt));
        result.setTimeUsed(SectionSeconds.NONE);
        if (attempt != null) {
            result.addAttempt(attempt);
        }
        for (AnswerEvaluation evaluation : evaluations) {
            result.addEvaluation(evaluation);
        }
        return results.save(result);
    }

    private static AnswerEvaluation done(AnswerType type, int score) {
        AnswerEvaluation evaluation = new AnswerEvaluation(type, "answer");
        evaluation.complete(score, "ok", Instant.parse("2026-12-20T10:05:00Z"));
        return evaluation;
    }

    private static QuestionAttempt attempt(String optionsJson) {
        return new QuestionAttempt(1, "Topic", null, null, "Q?", "b", "a", false, "Why.", optionsJson);
    }

    private MvcResult fetch(String url) throws Exception {
        return mvc.perform(get(url).with(user("ada"))).andReturn();
    }

    @Test
    void threeResultsOfDifferentLayoutsAndEqualTimestampsAreOrderedAndEachKeepsItsOwnMath() throws Exception {
        AssessmentResult oldest = save("2026-12-10T10:00:00Z", null, done(AnswerType.CODING, 100));
        // Same instant: the higher id comes first. The design row is missing, which is FAILED and gives no total.
        AssessmentResult sameA = save("2026-12-20T10:00:00Z", null, done(AnswerType.CODE_REVIEW, 100));
        AssessmentResult sameB = save("2026-12-20T10:00:00Z", null,
                done(AnswerType.CODE_REVIEW, 100), done(AnswerType.DESIGN, 100));

        MvcResult response = fetch("/api/learning/results");
        assertThat(response.getResponse().getStatus()).isEqualTo(200);
        JsonNode list = JSON.readTree(response.getResponse().getContentAsString());

        assertThat(list).extracting(n -> n.get("id").asLong())
                .containsExactly(sameB.getId(), sameA.getId(), oldest.getId());
        assertThat(list.get(0).get("totalPoints").asInt()).isEqualTo(20 + 60);
        assertThat(list.get(0).get("maxPoints").asInt()).isEqualTo(100);
        JsonNode missingDesign = list.get(1);
        assertThat(missingDesign.get("totalPoints").isNull()).isTrue();
        assertThat(missingDesign.get("parts")).extracting(p -> p.get("status").asString())
                .containsExactly("DONE", "FAILED");
        assertThat(missingDesign.get("maxPoints").asInt()).isEqualTo(100);
        assertThat(list.get(2).get("multipleChoiceMaxPoints").asInt()).isEqualTo(50);
        assertThat(list.get(2).get("maxPoints").asInt()).isEqualTo(100);
    }

    @Test
    void aResultWithoutAttemptsIsServedWithAnEmptyQuestionList() throws Exception {
        AssessmentResult empty = save("2026-12-20T10:00:00Z", null,
                done(AnswerType.CODE_REVIEW, 100), done(AnswerType.DESIGN, 0));

        MvcResult response = fetch("/api/learning/results/" + empty.getId());

        assertThat(response.getResponse().getStatus()).isEqualTo(200);
        JsonNode detail = JSON.readTree(response.getResponse().getContentAsString());
        assertThat(detail.get("questions").isArray()).isTrue();
        assertThat(detail.get("questions")).isEmpty();
        assertThat(detail.get("totalPoints").asInt()).isEqualTo(20 + 30);
    }

    @Test
    void oddOptionsTextNeverFailsTheDetailAndNeverLeaksAnythingButStrings() throws Exception {
        for (String odd : List.of("[]", "\"just text\"", "null", "42", "{\"a\":1}", "[[\"x\"]]", "[{\"a\":1}]", " ")) {
            AssessmentResult saved = save("2026-12-20T10:00:00Z", attempt(odd));

            MvcResult response = fetch("/api/learning/results/" + saved.getId());

            assertThat(response.getResponse().getStatus()).as(odd).isEqualTo(200);
            JsonNode options = JSON.readTree(response.getResponse().getContentAsString())
                    .get("questions").get(0).get("options");
            assertThat(options.isNull() || options.isArray()).as(odd).isTrue();
            if (options.isArray()) {
                options.forEach(o -> assertThat(o.isString()).as(odd).isTrue());
            }
        }
    }

    @Test
    void aNonNumericOrNegativeIdIsAClientErrorNotAServerError() throws Exception {
        assertThat(fetch("/api/learning/results/abc").getResponse().getStatus()).isEqualTo(400);
        assertThat(fetch("/api/learning/results/-1").getResponse().getStatus()).isEqualTo(404);
    }
}
