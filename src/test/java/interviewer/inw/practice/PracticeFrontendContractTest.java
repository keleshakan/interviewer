package interviewer.inw.practice;

import interviewer.inw.assessment.AssessmentSchema;
import interviewer.inw.assessment.Seniority;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Reads the browser files as text and checks the names the backend and the page must agree on. There is no build step
 * and no JS test runner, so a topic added on one side only would otherwise go unnoticed.
 */
class PracticeFrontendContractTest {

    private static final Path COMPONENTS = Path.of("src/main/resources/static/js/components");

    private static String read(String name) throws IOException {
        return Files.readString(COMPONENTS.resolve(name));
    }

    private static List<String> quoted(String arrayBody) {
        List<String> values = new ArrayList<>();
        Matcher m = Pattern.compile("'((?:[^'\\\\]|\\\\.)*)'").matcher(arrayBody);
        while (m.find()) {
            values.add(m.group(1).replace("\\'", "'"));
        }
        return values;
    }

    @Test
    void practiceTopicsInThePageAreTheServersTopicsInTheSameOrder() throws IOException {
        Matcher m = Pattern.compile("const PRACTICE_TOPICS = \\[(.*?)\\];", Pattern.DOTALL)
                .matcher(read("PracticeComponent.js"));
        assertThat(m.find()).as("PRACTICE_TOPICS constant").isTrue();

        assertThat(quoted(m.group(1))).containsExactlyElementsOf(AssessmentSchema.TOPICS);
    }

    @Test
    void theLevelValuesThePageSendsAreTheOnesTheServerAccepts() throws IOException {
        Matcher m = Pattern.compile("const SENIORITY_LEVELS = \\[(.*?)\\n\\];", Pattern.DOTALL)
                .matcher(read("SeniorityComponent.js"));
        assertThat(m.find()).isTrue();
        List<String> values = new ArrayList<>();
        Matcher v = Pattern.compile("value:\\s*'([^']+)'").matcher(m.group(1));
        while (v.find()) {
            values.add(v.group(1));
        }

        assertThat(values).containsExactlyElementsOf(
                Arrays.stream(Seniority.values()).map(Seniority::value).toList());
        values.forEach(value -> assertThat(Seniority.fromValue(value)).isPresent());
    }

    @Test
    void thePagesRecogniseTheServersReplacedMessageAndTheEmptyCode() throws IOException {
        Matcher m = Pattern.compile("const QUIZ_SESSION_REPLACED = '([^']+)'").matcher(read("QuizRunner.js"));
        assertThat(m.find()).isTrue();

        assertThat(PracticeService.REPLACED).startsWith(m.group(1));
        // "Already answered." must not look like a replaced session, or the page would offer a pointless restart.
        assertThat(PracticeService.ALREADY_ANSWERED).doesNotStartWith(m.group(1));
        assertThat(read("PracticeComponent.js")).contains("body.code === 'EMPTY'");
    }

    @Test
    void thePagesReadAndSendTheFieldNamesOfTheContract() throws IOException {
        String runner = read("QuizRunner.js");
        for (String name : List.of("sessionId", "number", "answer", "correctOptionIndex", "explanation", "correct")) {
            assertThat(runner).contains(name);
        }
        String progress = read("ProgressComponent.js");
        for (String name : List.of("assessments", "averageSeconds", "resultId", "percent",
                "multipleChoice", "codeReview", "design", "totalPoints", "reviewPoints", "designPoints")) {
            assertThat(progress).contains(name);
        }
        // The page labels every direction the server can send.
        for (var direction : interviewer.inw.learning.TrendsView.Direction.values()) {
            assertThat(progress).contains(direction.name() + ":");
        }
    }
}
