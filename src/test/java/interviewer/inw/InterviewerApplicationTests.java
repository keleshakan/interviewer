package interviewer.inw;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * Starts the whole application context. Uses its own in-memory H2 database, so it needs neither PostgreSQL nor
 * the H2 file under ./data. The Claude API is not needed either: nothing calls the model at startup.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:context-test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect"
})
class InterviewerApplicationTests {

    @Test
    void contextLoads() {
    }
}
