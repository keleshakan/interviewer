package interviewer.inw.practice;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/** The review page and the shared quiz runner agree with the backend on names and messages (no JS runner exists). */
class ReviewFrontendContractTest {

    private static final Path COMPONENTS = Path.of("src/main/resources/static/js/components");

    private static String read(String name) throws IOException {
        return Files.readString(COMPONENTS.resolve(name));
    }

    @Test
    void theRunnerRecognisesTheReviewSessionReplacedMessage() throws IOException {
        Matcher m = Pattern.compile("const QUIZ_REVIEW_SESSION_REPLACED = '([^']+)'").matcher(read("QuizRunner.js"));
        assertThat(m.find()).isTrue();
        assertThat(ReviewSessionService.REPLACED).startsWith(m.group(1));
        assertThat(read("QuizRunner.js")).contains("message.startsWith(QUIZ_REVIEW_SESSION_REPLACED)");
    }

    @Test
    void theReviewPageUsesTheSummaryAndStartFieldNamesAndEndpoints() throws IOException {
        String page = read("ReviewComponent.js");
        for (String name : List.of("dueCount", "totalCount", "nextDueAt", "boxes", "sessionId", "questions", "message",
                "/api/review/summary", "/api/review/start", "/api/review/answer")) {
            assertThat(page).contains(name);
        }
        assertThat(page).doesNotContain("v-html=");
    }

    @Test
    void theNavbarAndDashboardReadDueCountAndStaySilentOnFailure() throws IOException {
        for (String file : List.of("AppNavbar.js", "DashboardComponent.js")) {
            String text = read(file);
            assertThat(text).contains("/api/review/summary").contains("body.dueCount");
            String due = text.substring(text.indexOf("async loadDueCount"));
            due = due.substring(0, due.indexOf("\n        },"));
            assertThat(due).as(file + " due fetch must not redirect on 401").doesNotContain("401").doesNotContain("$router");
        }
        assertThat(read("AppNavbar.js")).contains("`Review, ${this.dueCount} due`");
    }
}
