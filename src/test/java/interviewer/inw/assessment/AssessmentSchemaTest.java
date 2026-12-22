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
        collectUnboundedStrings(AssessmentSchema.multipleChoice(5, 3, 2), "$", unbounded);
        collectUnboundedStrings(AssessmentSchema.codeReview(4), "$", unbounded);
        collectUnboundedStrings(AssessmentSchema.design(), "$", unbounded);
        collectUnboundedStrings(AssessmentSchema.review(10), "$", unbounded);
        assertThat(unbounded).isEmpty();
    }

    @Test
    void theReviewHasExactlyTheLevelsNumberOfIssuesAndTheDesignABoundedRubric() {
        Map<String, Object> issues = property(AssessmentSchema.codeReview(5), "issues");
        assertThat(issues.get("minItems")).isEqualTo(5);
        assertThat(issues.get("maxItems")).isEqualTo(5);
        assertThat((Integer) property(AssessmentSchema.codeReview(5), "code").get("maxLength"))
                .isEqualTo(AssessmentSchema.MAX_REVIEW_CODE);

        Map<String, Object> rubric = property(AssessmentSchema.design(), "rubric");
        assertThat(rubric.get("minItems")).isEqualTo(AssessmentSchema.MIN_RUBRIC_ITEMS);
        assertThat(rubric.get("maxItems")).isEqualTo(AssessmentSchema.MAX_RUBRIC_ITEMS);
        Map<String, Object> weight = property(items(rubric), "weight");
        assertThat(weight.get("enum")).isEqualTo(List.of(1, 2, 3));
    }

    @Test
    void theAiPromptComesBeforeTheIssuesAndEachIssueHasAPromptGapAndTheNewCategories() {
        Map<String, Object> schema = AssessmentSchema.codeReview(4);
        List<String> names = propertyNames(schema);
        assertThat(names.indexOf("aiPrompt")).isGreaterThanOrEqualTo(0).isLessThan(names.indexOf("issues"));
        assertThat(names.indexOf("issues")).isLessThan(names.indexOf("code"));
        Map<String, Object> issue = items(property(schema, "issues"));
        assertThat(propertyNames(issue)).contains("promptGap");
        assertThat(property(issue, "category").get("enum")).asList().contains("API_MISUSE", "EDGE_CASE", "BUG");
    }

    @Test
    void codeQuestionsStillRequireASnippet() {
        Map<String, Object> codeQuestions = property(AssessmentSchema.multipleChoice(5, 3, 2), "codeQuestions");
        Map<String, Object> code = property(items(codeQuestions), "code");
        assertThat(code.get("minLength")).isEqualTo(AssessmentSchema.MIN_CODE_LENGTH);
        assertThat((Integer) code.get("maxLength")).isGreaterThan(AssessmentSchema.MIN_CODE_LENGTH);
    }

    @Test
    void aGroupCallAsksForOnlyItsOwnGroup() {
        assertThat(propertyNames(AssessmentSchema.multipleChoice(3, 0, 0))).containsExactly("storyQuestions");
        assertThat(propertyNames(AssessmentSchema.multipleChoice(0, 3, 0))).containsExactly("codeQuestions");
        assertThat(propertyNames(AssessmentSchema.multipleChoice(0, 0, 4))).containsExactly("conceptQuestions");
        Map<String, Object> concepts = property(AssessmentSchema.multipleChoice(0, 0, 4), "conceptQuestions");
        assertThat(concepts.get("minItems")).isEqualTo(4);
        assertThat(concepts.get("maxItems")).isEqualTo(4);
    }

    @SuppressWarnings("unchecked")
    private static List<String> propertyNames(Map<String, Object> schema) {
        return List.copyOf(((Map<String, Object>) schema.get("properties")).keySet());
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
