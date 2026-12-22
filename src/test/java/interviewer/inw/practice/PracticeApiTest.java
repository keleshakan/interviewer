package interviewer.inw.practice;

import interviewer.inw.assessment.Seniority;
import interviewer.inw.bank.BankMultipleChoice;
import interviewer.inw.bank.BankMultipleChoiceRepository;
import interviewer.inw.bank.BankServingRepository;
import interviewer.inw.learning.QuestionAttemptRepository;
import interviewer.inw.user.User;
import interviewer.inw.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Practice through the real security chain, controller, bank queries and an in-memory H2 database: sign-in, session
 * binding, no-store, error bodies and what is written to the database. No server is started, no model is called.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:practice-api;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect"
})
class PracticeApiTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Instant NOW = Instant.parse("2026-12-22T10:00:00Z");

    @Autowired
    private WebApplicationContext context;
    @Autowired
    private UserRepository users;
    @Autowired
    private BankMultipleChoiceRepository bank;
    @Autowired
    private BankServingRepository servings;
    @Autowired
    private QuestionAttemptRepository attempts;

    private MockMvc mvc;
    private int hashes;

    @BeforeEach
    void seed() {
        servings.deleteAll();
        bank.deleteAll();
        users.deleteAll();
        users.save(new User("ada", "x"));
        users.save(new User("eve", "x"));
        for (int i = 1; i <= 3; i++) {
            bank.save(new BankMultipleChoice(Seniority.MID, "concept", "kind", false, "Collections", null, null,
                    "Question " + i + "?", "Right " + i, List.of("Wrong a", "Wrong b", "Wrong c"),
                    "EXPLANATION_MARKER_" + i, false, "hash-" + (hashes++), "BANK_JOB", "model", NOW));
        }
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    private MockHttpServletResponse send(String url, String body, String username, MockHttpSession session)
            throws Exception {
        var request = post(url).contentType("application/json").content(body).session(session);
        if (username != null) {
            request = request.with(user(username));
        }
        return mvc.perform(request).andReturn().getResponse();
    }

    private static String start(String level, int count) {
        return "{\"level\":\"" + level + "\",\"topics\":[\"Collections\"],\"count\":" + count + "}";
    }

    private static String answer(String sessionId, int number, int answer) {
        return "{\"sessionId\":\"" + sessionId + "\",\"number\":" + number + ",\"answer\":" + answer + "}";
    }

    @Test
    void anonymousRequestsAreRefused() throws Exception {
        assertThat(send("/api/practice/start", start("mid", 3), null, new MockHttpSession()).getStatus())
                .isEqualTo(401);
        assertThat(send("/api/practice/answer", answer("x", 1, 0), null, new MockHttpSession()).getStatus())
                .isEqualTo(401);
    }

    @Test
    void startServesTheQuestionsWithoutAnyKeyAndWithNoStore() throws Exception {
        MockHttpServletResponse response = send("/api/practice/start", start("mid", 3), "ada", new MockHttpSession());

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getHeader("Cache-Control")).contains("no-store");
        String body = response.getContentAsString();
        assertThat(body).doesNotContain("EXPLANATION_MARKER").doesNotContainIgnoringCase("correct")
                .doesNotContainIgnoringCase("explanation").doesNotContainIgnoringCase("bankId");
        JsonNode json = JSON.readTree(body);
        assertThat(json.get("served").asInt()).isEqualTo(3);
        assertThat(json.get("shortfall").asBoolean()).isFalse();
        assertThat(json.get("message").isNull()).isTrue();
        assertThat(json.get("questions")).hasSize(3);
        assertThat(json.get("questions").get(0).get("options")).hasSize(4);
    }

    @Test
    void aThinBankSaysSoAndAnEmptyBankIs409() throws Exception {
        JsonNode thin = JSON.readTree(send("/api/practice/start", start("mid", 10), "ada", new MockHttpSession())
                .getContentAsString());
        assertThat(thin.get("served").asInt()).isEqualTo(3);
        assertThat(thin.get("shortfall").asBoolean()).isTrue();
        assertThat(thin.get("message").asString()).isEqualTo(
                "Only 3 questions are in the bank for these topics at this level.");

        MockHttpServletResponse empty = send("/api/practice/start", start("senior", 5), "ada", new MockHttpSession());
        assertThat(empty.getStatus()).isEqualTo(409);
        assertThat(JSON.readTree(empty.getContentAsString()).get("code").asString()).isEqualTo("EMPTY");
    }

    @Test
    void badStartInputIs400WithAMessage() throws Exception {
        for (String body : List.of(start("expert", 3), start("mid", 0), start("mid", 21),
                "{\"level\":\"mid\",\"topics\":[\"Cooking\"]}", "{\"level\":\"mid\",\"count\":\"many\"}", "")) {
            MockHttpServletResponse response = send("/api/practice/start", body, "ada", new MockHttpSession());
            assertThat(response.getStatus()).as(body).isEqualTo(400);
            assertThat(JSON.readTree(response.getContentAsString()).get("message").asString()).isNotBlank();
        }
    }

    @Test
    void theKeyComesOnlyWithTheAnswerAndOnlyOnce() throws Exception {
        MockHttpSession session = new MockHttpSession();
        JsonNode started = JSON.readTree(send("/api/practice/start", start("mid", 3), "ada", session)
                .getContentAsString());
        String id = started.get("sessionId").asString();

        MockHttpServletResponse first = send("/api/practice/answer", answer(id, 1, 0), "ada", session);
        assertThat(first.getStatus()).isEqualTo(200);
        assertThat(first.getHeader("Cache-Control")).contains("no-store");
        JsonNode result = JSON.readTree(first.getContentAsString());
        assertThat(result.get("explanation").asString()).startsWith("EXPLANATION_MARKER_");
        assertThat(result.get("correctOptionIndex").asInt()).isBetween(0, 3);
        assertThat(result.get("answeredCount").asInt()).isEqualTo(1);
        assertThat(result.get("totalCount").asInt()).isEqualTo(3);
        String optionText = started.get("questions").get(0).get("options")
                .get(result.get("correctOptionIndex").asInt()).asString();
        assertThat(optionText).startsWith("Right ");

        MockHttpServletResponse again = send("/api/practice/answer", answer(id, 1, 1), "ada", session);
        // A retry (even with another answer) gets the same result.
        assertThat(again.getStatus()).isEqualTo(200);
        assertThat(JSON.readTree(again.getContentAsString())).isEqualTo(result);
        assertThat(send("/api/practice/answer", answer(id, 1, 7), "ada", session).getStatus()).isEqualTo(400);
        assertThat(send("/api/practice/answer", answer(id, 4, 1), "ada", session).getStatus()).isEqualTo(400);
        assertThat(send("/api/practice/answer", answer(id, 2, 4), "ada", session).getStatus()).isEqualTo(400);
        assertThat(send("/api/practice/answer", answer("other", 2, 1), "ada", session).getStatus()).isEqualTo(409);
    }

    @Test
    void aNewSessionReplacesTheOldOne() throws Exception {
        MockHttpSession session = new MockHttpSession();
        String first = JSON.readTree(send("/api/practice/start", start("mid", 3), "ada", session)
                .getContentAsString()).get("sessionId").asString();
        send("/api/practice/start", start("mid", 3), "ada", session);

        MockHttpServletResponse response = send("/api/practice/answer", answer(first, 1, 0), "ada", session);

        assertThat(response.getStatus()).isEqualTo(409);
        assertThat(JSON.readTree(response.getContentAsString()).get("message").asString())
                .isEqualTo("This practice session was replaced. Start a new one.");
    }

    @Test
    void anotherUserCannotUseTheSessionOrIdOfThefirst() throws Exception {
        MockHttpSession adas = new MockHttpSession();
        String id = JSON.readTree(send("/api/practice/start", start("mid", 3), "ada", adas).getContentAsString())
                .get("sessionId").asString();

        // Eve has her own HTTP session: nothing there, so the id is unknown.
        assertThat(send("/api/practice/answer", answer(id, 1, 0), "eve", new MockHttpSession()).getStatus())
                .isEqualTo(409);
        // Even with the same HTTP session id (a stolen cookie after a login swap), the session is bound to ada.
        assertThat(send("/api/practice/answer", answer(id, 1, 0), "eve", adas).getStatus()).isEqualTo(409);
        assertThat(servings.findAll()).isEmpty();
        // Ada can still answer.
        assertThat(send("/api/practice/answer", answer(id, 1, 0), "ada", adas).getStatus()).isEqualTo(200);
    }

    @Test
    void onlyAnsweredQuestionsArePractisedAsMcpAndNoAttemptsAreSaved() throws Exception {
        MockHttpSession session = new MockHttpSession();
        String id = JSON.readTree(send("/api/practice/start", start("mid", 3), "ada", session).getContentAsString())
                .get("sessionId").asString();
        assertThat(servings.findAll()).as("starting marks nothing").isEmpty();

        send("/api/practice/answer", answer(id, 2, 0), "ada", session);

        assertThat(servings.findAll()).hasSize(1).allSatisfy(s -> assertThat(s.getQuestionType()).isEqualTo("MCP"));
        assertThat(attempts.count()).isZero();
        assertThat(servings.servedIds(users.findByUsername("ada").orElseThrow().getId(), "MC")).isEmpty();
    }
}
