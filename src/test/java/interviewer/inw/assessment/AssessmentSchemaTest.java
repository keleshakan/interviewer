package interviewer.inw.assessment;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class AssessmentSchemaTest {

    /** A model stuck repeating itself fills the whole context unless the grammar makes it close the string. */
    @Test
    void everyFreeTextStringHasAnUpperBound() {
        List<String> unbounded = new ArrayList<>();
        collectUnboundedStrings(AssessmentSchema.schema(), "$", unbounded);
        assertThat(unbounded).isEmpty();
    }

    @Test
    void thereAreExactlyTwoCodingQuestionsAndNoClassicQuestion() {
        Map<String, Object> coding = property(AssessmentSchema.schema(), "codingQuestions");
        assertThat(coding.get("minItems")).isEqualTo(2);
        assertThat(coding.get("maxItems")).isEqualTo(2);
        assertThat(property(AssessmentSchema.schema(), "classicQuestion")).isNull();
    }

    @Test
    void codeQuestionsStillRequireASnippet() {
        Map<String, Object> codeQuestions = property(AssessmentSchema.schema(), "codeQuestions");
        Map<String, Object> code = property(items(codeQuestions), "code");
        assertThat(code.get("minLength")).isEqualTo(AssessmentSchema.MIN_CODE_LENGTH);
        assertThat((Integer) code.get("maxLength")).isGreaterThan(AssessmentSchema.MIN_CODE_LENGTH);
    }

    @SuppressWarnings("unchecked")
    private static void collectUnboundedStrings(Map<String, Object> node, String path, List<String> unbounded) {
        if ("string".equals(node.get("type")) && !node.containsKey("enum") && !node.containsKey("maxLength")) {
            unbounded.add(path);
        }
        if (node.get("properties") instanceof Map<?, ?> properties) {
            properties.forEach((name, child) ->
                    collectUnboundedStrings((Map<String, Object>) child, path + "." + name, unbounded));
        }
        if (node.get("items") instanceof Map<?, ?> items) {
            collectUnboundedStrings((Map<String, Object>) items, path + "[]", unbounded);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> property(Map<String, Object> schema, String name) {
        return (Map<String, Object>) ((Map<String, Object>) schema.get("properties")).get(name);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> items(Map<String, Object> arraySchema) {
        return (Map<String, Object>) arraySchema.get("items");
    }
}
