package interviewer.inw.practice;

import interviewer.inw.assessment.Seniority;
import interviewer.inw.bank.BankMultipleChoice;
import interviewer.inw.bank.BankMultipleChoiceRepository;
import interviewer.inw.bank.BankServingRepository;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** The start limit and a few page-facing contracts over HTTP, with a limit of 2 so the test stays small. */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:practice-limit-api;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect",
        "practice.max-starts-per-hour=2"
})
class PracticeLimitApiTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired
    private WebApplicationContext context;
    @Autowired
    private UserRepository users;
    @Autowired
    private BankMultipleChoiceRepository bank;
    @Autowired
    private BankServingRepository servings;

    private MockMvc mvc;

    @BeforeEach
    void seed() {
        servings.deleteAll();
        bank.deleteAll();
        users.deleteAll();
        users.save(new User("limit-ada", "x"));
        users.save(new User("limit-eve", "x"));
        bank.save(new BankMultipleChoice(Seniority.MID, "concept", "kind", false, "Collections", null, null,
                "Question?", "Right", List.of("Wrong a", "Wrong b", "Wrong c"), "Why", false, "limit-hash",
                "BANK_JOB", "model", Instant.parse("2026-12-22T10:00:00Z")));
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    private MockHttpServletResponse start(String username, String body) throws Exception {
        return mvc.perform(post("/api/practice/start").contentType("application/json").content(body)
                .session(new MockHttpSession()).with(user(username))).andReturn().getResponse();
    }

    @Test
    void theThirdStartInTheHourIs429WithAMessageAndNoStoreAndOtherUsersAreNotAffected() throws Exception {
        String ok = "{\"level\":\"mid\",\"topics\":[],\"count\":1}";
        assertThat(start("limit-ada", ok).getStatus()).isEqualTo(200);
        assertThat(start("limit-ada", ok).getStatus()).isEqualTo(200);

        MockHttpServletResponse limited = start("limit-ada", ok);
        assertThat(limited.getStatus()).isEqualTo(429);
        assertThat(limited.getHeader("Cache-Control")).contains("no-store");
        assertThat(JSON.readTree(limited.getContentAsString()).get("message").asString())
                .isEqualTo("Too many practice sessions started. Please try again later.");
        assertThat(start("limit-eve", ok).getStatus()).isEqualTo(200);
    }

    @Test
    void statsListsOnlyTopicsThatHaveQuestionsSoThePageMustTreatMissingAsZero() throws Exception {
        MockHttpServletResponse response = mvc.perform(get("/api/bank/stats").with(user("limit-ada"))).andReturn()
                .getResponse();

        assertThat(response.getStatus()).isEqualTo(200);
        JsonNode levels = JSON.readTree(response.getContentAsString()).get("levels");
        assertThat(levels).hasSize(3);
        JsonNode mid = levels.get(1);
        assertThat(mid.get("level").asString()).isEqualTo("mid");
        assertThat(mid.get("topics")).hasSize(1);
        assertThat(mid.get("topics").get(0).get("topic").asString()).isEqualTo("Collections");
        assertThat(mid.get("topics").get(0).get("count").asInt()).isEqualTo(1);
        assertThat(levels.get(0).get("topics")).isEmpty();
    }
}
