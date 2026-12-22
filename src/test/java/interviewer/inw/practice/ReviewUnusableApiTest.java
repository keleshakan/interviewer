package interviewer.inw.practice;

import interviewer.inw.assessment.Seniority;
import interviewer.inw.learning.AssessmentResult;
import interviewer.inw.learning.AssessmentResultRepository;
import interviewer.inw.learning.MutableClock;
import interviewer.inw.learning.MutableClockConfig;
import interviewer.inw.learning.QuestionAttempt;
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
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** An item whose snapshot cannot be rebuilt is pushed out of the due list for good, seen through the real endpoints. */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:review-unusable;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect"
})
@Import(MutableClockConfig.class)
class ReviewUnusableApiTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired
    private WebApplicationContext context;
    @Autowired
    private UserRepository users;
    @Autowired
    private AssessmentResultRepository results;
    @Autowired
    private ReviewItemRepository items;
    @Autowired
    private ReviewScheduler scheduler;
    @Autowired
    private MutableClock clock;

    private MockMvc mvc;

    @BeforeEach
    void seed() {
        items.deleteAll();
        results.deleteAll();
        users.deleteAll();
        users.save(new User("ada", "x"));
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @Test
    void startWithOnlyAnUnusableItemIsNothingDueAndTheSummaryNoLongerCountsIt() throws Exception {
        User ada = users.findByUsername("ada").orElseThrow();
        AssessmentResult result = new AssessmentResult(ada, Seniority.MID, 0, 1, clock.instant());
        // The correct answer is not among the stored options: the snapshot cannot be rebuilt.
        result.addAttempt(new QuestionAttempt(1, "Collections", null, null, "Broken?", "x", "not there", false, "why",
                "[\"a\",\"b\",\"c\",\"d\"]"));
        results.saveAndFlush(result);
        scheduler.afterRecord(ada, result);
        clock.advance(Duration.ofDays(2));

        assertThat(dueCount()).isEqualTo(1);
        MockHttpServletResponse start = mvc.perform(post("/api/review/start").contentType("application/json")
                .with(user("ada")).session(new MockHttpSession())).andReturn().getResponse();
        assertThat(start.getStatus()).isEqualTo(409);
        assertThat(JSON.readTree(start.getContentAsString()).get("code").asString()).isEqualTo("NOTHING_DUE");

        assertThat(dueCount()).as("postponed, no longer due").isZero();
        assertThat(items.count()).as("the row is kept").isEqualTo(1);
    }

    private int dueCount() throws Exception {
        var body = mvc.perform(get("/api/review/summary").with(user("ada"))).andReturn().getResponse()
                .getContentAsString();
        return JSON.readTree(body).get("dueCount").asInt();
    }
}
