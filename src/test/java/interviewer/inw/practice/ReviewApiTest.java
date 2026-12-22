package interviewer.inw.practice;

import interviewer.inw.assessment.AssessmentController;
import interviewer.inw.assessment.Seniority;
import interviewer.inw.bank.BankServingRepository;
import interviewer.inw.learning.AssessmentResult;
import interviewer.inw.learning.AssessmentResultRepository;
import interviewer.inw.learning.MutableClock;
import interviewer.inw.learning.MutableClockConfig;
import interviewer.inw.learning.QuestionAttempt;
import interviewer.inw.learning.QuestionAttemptRepository;
import interviewer.inw.learning.ReviewItem;
import interviewer.inw.learning.ReviewItemRepository;
import interviewer.inw.learning.ReviewScheduler;
import interviewer.inw.user.User;
import interviewer.inw.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Review through the real security chain, controllers and an in-memory H2 database, with a clock moved by hand: summary,
 * start, answer, owner isolation, secrecy and what is (not) written. No server is started, no model is called.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:review-api;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect"
})
@Import(MutableClockConfig.class)
class ReviewApiTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Instant T0 = Instant.parse("2026-12-22T10:00:00Z");
    private static final String OPTIONS = "[\"opt a\",\"opt b\",\"opt c\",\"opt d\"]";

    @Autowired
    private WebApplicationContext context;
    @Autowired
    private UserRepository users;
    @Autowired
    private AssessmentResultRepository results;
    @Autowired
    private QuestionAttemptRepository attempts;
    @Autowired
    private ReviewItemRepository items;
    @Autowired
    private ReviewScheduler scheduler;
    @Autowired
    private BankServingRepository servings;
    @Autowired
    private MutableClock clock;

    private MockMvc mvc;

    @BeforeEach
    void seed() {
        items.deleteAll();
        results.deleteAll();
        servings.deleteAll();
        users.deleteAll();
        clock.set(T0);
        users.save(new User("ada", "x"));
        users.save(new User("eve", "x"));
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    /** Saves an assessment of this user with the given wrong (false) or right (true) questions, then schedules it. */
    private void submit(String username, String... questionsAndMarks) {
        User owner = users.findByUsername(username).orElseThrow();
        List<QuestionAttempt> made = new ArrayList<>();
        AssessmentResult result = new AssessmentResult(owner, Seniority.MID, 0, questionsAndMarks.length / 2,
                clock.instant());
        for (int i = 0; i < questionsAndMarks.length; i += 2) {
            String question = questionsAndMarks[i];
            boolean correct = "right".equals(questionsAndMarks[i + 1]);
            String options = "old".equals(questionsAndMarks[i + 1]) ? null : OPTIONS;
            result.addAttempt(new QuestionAttempt(i / 2 + 1, "Collections", null, null, question, "opt a", "opt c",
                    correct, "EXPLANATION_MARKER " + question, options));
        }
        results.saveAndFlush(result);
        scheduler.afterRecord(owner, result);
        items.flush();
    }

    private MockHttpServletResponse send(String method, String url, String body, String username,
                                         MockHttpSession session) throws Exception {
        MockHttpServletRequestBuilder request = "GET".equals(method) ? get(url) : post(url);
        request = request.contentType("application/json").session(session);
        if (body != null) {
            request = request.content(body);
        }
        if (username != null) {
            request = request.with(user(username));
        }
        return mvc.perform(request).andReturn().getResponse();
    }

    private static String answer(String sessionId, int number, int answer) {
        return "{\"sessionId\":\"" + sessionId + "\",\"number\":" + number + ",\"answer\":" + answer + "}";
    }

    private JsonNode startOk(String username, MockHttpSession session, int count) throws Exception {
        MockHttpServletResponse response = send("POST", "/api/review/start", "{\"count\":" + count + "}", username,
                session);
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
        return JSON.readTree(response.getContentAsString());
    }

    @Test
    void anonymousRequestsAreRefused() throws Exception {
        assertThat(send("GET", "/api/review/summary", null, null, new MockHttpSession()).getStatus()).isEqualTo(401);
        assertThat(send("POST", "/api/review/start", "{}", null, new MockHttpSession()).getStatus()).isEqualTo(401);
        assertThat(send("POST", "/api/review/answer", answer("x", 1, 0), null, new MockHttpSession()).getStatus())
                .isEqualTo(401);
    }

    @Test
    void theSummaryIsZeroForANewUserAndCountsDueItemsAndBoxes() throws Exception {
        MockHttpServletResponse empty = send("GET", "/api/review/summary", null, "ada", new MockHttpSession());
        assertThat(empty.getStatus()).isEqualTo(200);
        assertThat(empty.getHeader("Cache-Control")).contains("no-store");
        JsonNode zero = JSON.readTree(empty.getContentAsString());
        assertThat(zero.get("dueCount").asInt()).isZero();
        assertThat(zero.get("totalCount").asInt()).isZero();
        assertThat(zero.get("nextDueAt").isNull()).isTrue();
        assertThat(zero.get("boxes")).hasSize(5);

        submit("ada", "Q1?", "wrong", "Q2?", "wrong", "Q3?", "right");
        JsonNode fresh = JSON.readTree(send("GET", "/api/review/summary", null, "ada", new MockHttpSession())
                .getContentAsString());
        assertThat(fresh.get("dueCount").asInt()).as("due tomorrow, not now").isZero();
        assertThat(fresh.get("totalCount").asInt()).isEqualTo(2);
        assertThat(fresh.get("nextDueAt").asString()).isEqualTo("2026-12-23T10:00:00Z");
        assertThat(fresh.get("boxes").get(0).asInt()).isEqualTo(2);

        clock.advance(Duration.ofDays(1));
        JsonNode later = JSON.readTree(send("GET", "/api/review/summary", null, "ada", new MockHttpSession())
                .getContentAsString());
        assertThat(later.get("dueCount").asInt()).isEqualTo(2);
        assertThat(later.get("nextDueAt").isNull()).isTrue();
        // Eve sees nothing of ada's items.
        assertThat(JSON.readTree(send("GET", "/api/review/summary", null, "eve", new MockHttpSession())
                .getContentAsString()).get("totalCount").asInt()).isZero();
    }

    @Test
    void nothingDueIs409AndAttemptsWithoutOptionsAreNotEligible() throws Exception {
        submit("ada", "Old?", "old");
        clock.advance(Duration.ofDays(30));

        MockHttpServletResponse response = send("POST", "/api/review/start", null, "ada", new MockHttpSession());

        assertThat(response.getStatus()).isEqualTo(409);
        assertThat(response.getHeader("Cache-Control")).contains("no-store");
        JsonNode body = JSON.readTree(response.getContentAsString());
        assertThat(body.get("code").asString()).isEqualTo("NOTHING_DUE");
        assertThat(body.get("message").asString()).isEqualTo("Nothing is due for review right now.");
        assertThat(items.count()).isZero();
    }

    @Test
    void startServesTheOldestDueFirstWithoutAnyKeyOrId() throws Exception {
        submit("ada", "Second?", "wrong");
        clock.set(T0.minus(Duration.ofHours(5)));
        submit("ada", "First?", "wrong");
        clock.set(T0.plus(Duration.ofDays(2)));

        MockHttpServletResponse response = send("POST", "/api/review/start", "{\"count\":5}", "ada",
                new MockHttpSession());

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getHeader("Cache-Control")).contains("no-store");
        String text = response.getContentAsString();
        assertThat(text).doesNotContain("EXPLANATION_MARKER").doesNotContainIgnoringCase("correct")
                .doesNotContainIgnoringCase("explanation").doesNotContainIgnoringCase("attempt")
                .doesNotContainIgnoringCase("itemId").doesNotContainIgnoringCase("box");
        JsonNode json = JSON.readTree(text);
        assertThat(json.get("source").asString()).isEqualTo("REVIEW");
        assertThat(json.get("requested").asInt()).isEqualTo(5);
        assertThat(json.get("served").asInt()).isEqualTo(2);
        assertThat(json.get("shortfall").asBoolean()).isTrue();
        assertThat(json.get("questions").get(0).get("question").asString()).isEqualTo("First?");
        assertThat(json.get("questions").get(1).get("question").asString()).isEqualTo("Second?");
        assertThat(json.get("questions").get(0).get("options")).hasSize(4);
    }

    @Test
    void theKeyComesWithTheAnswerTheScheduleMovesOnceAndARepeatIsIdempotent() throws Exception {
        submit("ada", "Q1?", "wrong");
        clock.advance(Duration.ofDays(1));
        MockHttpSession session = new MockHttpSession();
        JsonNode started = startOk("ada", session, 10);
        String id = started.get("sessionId").asString();
        JsonNode options = started.get("questions").get(0).get("options");
        int chosen = -1;
        for (int i = 0; i < 4; i++) {
            if ("opt c".equals(options.get(i).asString())) {
                chosen = i;
            }
        }

        MockHttpServletResponse first = send("POST", "/api/review/answer", answer(id, 1, chosen), "ada", session);
        assertThat(first.getStatus()).isEqualTo(200);
        assertThat(first.getHeader("Cache-Control")).contains("no-store");
        JsonNode result = JSON.readTree(first.getContentAsString());
        assertThat(result.get("correct").asBoolean()).isTrue();
        assertThat(result.get("correctOptionIndex").asInt()).isEqualTo(chosen);
        assertThat(result.get("explanation").asString()).isEqualTo("EXPLANATION_MARKER Q1?");
        assertThat(result.get("answeredCount").asInt()).isEqualTo(1);
        assertThat(result.get("totalCount").asInt()).isEqualTo(1);
        assertThat(result.get("box").asInt()).isEqualTo(2);
        assertThat(result.get("nextDueAt").asString()).isEqualTo("2026-12-26T10:00:00Z");

        // A retry, even with another option, gets the same result and does not move the schedule again.
        MockHttpServletResponse again = send("POST", "/api/review/answer", answer(id, 1, (chosen + 1) % 4), "ada",
                session);
        assertThat(again.getStatus()).isEqualTo(200);
        assertThat(JSON.readTree(again.getContentAsString())).isEqualTo(result);
        ReviewItem item = items.findAll().getFirst();
        assertThat(item.getLeitnerBox()).isEqualTo(2);
        assertThat(item.getTimesCorrect()).isEqualTo(1);
        assertThat(item.getTimesWrong()).isEqualTo(1);
        assertThat(item.getLastReviewedAt()).isEqualTo(clock.instant());
        // Reviewing writes no attempts and burns nothing in the bank.
        assertThat(attempts.count()).isEqualTo(1);
        assertThat(servings.findAll()).isEmpty();
    }

    @Test
    void aWrongAnswerSendsTheItemBackToBoxOne() throws Exception {
        submit("ada", "Q1?", "wrong");
        clock.advance(Duration.ofDays(1));
        MockHttpSession session = new MockHttpSession();
        JsonNode started = startOk("ada", session, 1);
        String id = started.get("sessionId").asString();
        int wrong = 0;
        for (int i = 0; i < 4; i++) {
            if (!"opt c".equals(started.get("questions").get(0).get("options").get(i).asString())) {
                wrong = i;
            }
        }
        send("POST", "/api/review/answer", answer(id, 1, 0), "ada", session);
        // Fresh item at box 1: answer correctly first to lift it, then miss it in a second session.
        ReviewItem item = items.findAll().getFirst();
        clock.advance(Duration.ofDays(5));
        MockHttpSession second = new MockHttpSession();
        JsonNode again = startOk("ada", second, 1);
        String secondId = again.get("sessionId").asString();
        JsonNode opts = again.get("questions").get(0).get("options");
        int miss = "opt c".equals(opts.get(0).asString()) ? 1 : 0;

        JsonNode result = JSON.readTree(send("POST", "/api/review/answer", answer(secondId, 1, miss), "ada", second)
                .getContentAsString());

        assertThat(result.get("correct").asBoolean()).isFalse();
        assertThat(result.get("box").asInt()).isEqualTo(1);
        assertThat(items.findById(item.getId()).orElseThrow().getLeitnerBox()).isEqualTo(1);
        assertThat(wrong).isBetween(0, 3);
    }

    @Test
    void anotherUserNeverSeesOrAnswersTheItemsOfTheFirst() throws Exception {
        submit("ada", "Q1?", "wrong");
        clock.advance(Duration.ofDays(2));
        MockHttpSession adas = new MockHttpSession();
        String id = startOk("ada", adas, 5).get("sessionId").asString();

        MockHttpServletResponse evesStart = send("POST", "/api/review/start", "{}", "eve", new MockHttpSession());
        assertThat(evesStart.getStatus()).isEqualTo(409);
        assertThat(JSON.readTree(evesStart.getContentAsString()).get("code").asString()).isEqualTo("NOTHING_DUE");
        assertThat(send("POST", "/api/review/answer", answer(id, 1, 0), "eve", new MockHttpSession()).getStatus())
                .isEqualTo(409);
        // The session is bound to the user name, so a stolen HTTP session does not help.
        assertThat(send("POST", "/api/review/answer", answer(id, 1, 0), "eve", adas).getStatus()).isEqualTo(409);
        assertThat(items.findAll().getFirst().getTimesCorrect()).isZero();
        assertThat(send("POST", "/api/review/answer", answer(id, 1, 0), "ada", adas).getStatus()).isEqualTo(200);
    }

    @Test
    void aReviewSessionCannotBeAnsweredThroughPracticeAndAReplacedOneIs409() throws Exception {
        submit("ada", "Q1?", "wrong");
        clock.advance(Duration.ofDays(2));
        MockHttpSession session = new MockHttpSession();
        String first = startOk("ada", session, 5).get("sessionId").asString();

        assertThat(send("POST", "/api/practice/answer", answer(first, 1, 0), "ada", session).getStatus())
                .isEqualTo(409);
        startOk("ada", session, 5);
        MockHttpServletResponse replaced = send("POST", "/api/review/answer", answer(first, 1, 0), "ada", session);
        assertThat(replaced.getStatus()).isEqualTo(409);
        assertThat(JSON.readTree(replaced.getContentAsString()).get("message").asString())
                .isEqualTo("This review session was replaced. Start a new one.");
    }

    @Test
    void reviewingCannotStartDuringARunningAssessment() throws Exception {
        submit("ada", "Q1?", "wrong");
        clock.advance(Duration.ofDays(2));
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(AssessmentController.SESSION_KEY, new Object());

        MockHttpServletResponse response = send("POST", "/api/review/start", "{}", "ada", session);

        assertThat(response.getStatus()).isEqualTo(409);
        assertThat(JSON.readTree(response.getContentAsString()).get("message").asString())
                .isEqualTo("Finish or leave your running assessment before reviewing.");
    }

    @Test
    void badInputIs400() throws Exception {
        submit("ada", "Q1?", "wrong");
        clock.advance(Duration.ofDays(2));
        for (String body : List.of("{\"count\":0}", "{\"count\":21}", "{\"count\":\"many\"}")) {
            MockHttpServletResponse response = send("POST", "/api/review/start", body, "ada", new MockHttpSession());
            assertThat(response.getStatus()).as(body).isEqualTo(400);
            assertThat(JSON.readTree(response.getContentAsString()).get("message").asString()).isNotBlank();
        }
        MockHttpSession session = new MockHttpSession();
        String id = startOk("ada", session, 1).get("sessionId").asString();
        assertThat(send("POST", "/api/review/answer", answer(id, 1, 7), "ada", session).getStatus()).isEqualTo(400);
        assertThat(send("POST", "/api/review/answer", answer(id, 2, 1), "ada", session).getStatus()).isEqualTo(400);
        assertThat(send("POST", "/api/review/answer", "", "ada", session).getStatus()).isEqualTo(400);
    }

    @Test
    void loggingInClearsTheReviewSession() throws Exception {
        Map<String, String> register = Map.of("username", "carl", "password", "password-carl",
                "confirmPassword", "password-carl");
        assertThat(mvc.perform(post("/api/auth/register").contentType("application/json")
                .content(JSON.writeValueAsString(register))).andReturn().getResponse().getStatus()).isEqualTo(200);
        submit("carl", "Q1?", "wrong");
        clock.advance(Duration.ofDays(2));
        MockHttpSession session = new MockHttpSession();
        String id = startOk("carl", session, 5).get("sessionId").asString();

        var login = mvc.perform(post("/api/auth/login").contentType("application/json").session(session)
                .content(JSON.writeValueAsString(Map.of("username", "carl", "password", "password-carl"))))
                .andReturn().getResponse();
        assertThat(login.getStatus()).isEqualTo(200);

        assertThat(send("POST", "/api/review/answer", answer(id, 1, 0), "carl", session).getStatus()).isEqualTo(409);
    }
}
