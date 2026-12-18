package interviewer.inw.llm;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static interviewer.inw.llm.JsonSchemas.array;
import static interviewer.inw.llm.JsonSchemas.integerBetween;
import static interviewer.inw.llm.JsonSchemas.object;
import static interviewer.inw.llm.JsonSchemas.oneOf;
import static interviewer.inw.llm.JsonSchemas.props;
import static interviewer.inw.llm.JsonSchemas.string;
import static org.assertj.core.api.Assertions.assertThat;

class JsonSchemasTest {

    @SuppressWarnings("unchecked")
    private static Map<String, Object> child(Map<String, Object> node, String property) {
        return (Map<String, Object>) ((Map<String, Object>) node.get("properties")).get(property);
    }

    @Test
    void lengthBoundsMoveIntoTheDescription() {
        Map<String, Object> schema = object(props("title", string("The title", 3, 400)));

        Map<String, Object> title = child(JsonSchemas.sanitizeForClaude(schema), "title");

        assertThat(title).doesNotContainKeys("minLength", "maxLength");
        assertThat(title.get("description").toString())
                .startsWith("The title.")
                .contains("at least 3 characters")
                .contains("at most 400 characters");
    }

    @Test
    void aFieldWithoutDescriptionGetsOne() {
        Map<String, Object> schema = object(props("n", props("type", "integer", "minimum", 1, "maximum", 5)));

        Map<String, Object> n = child(JsonSchemas.sanitizeForClaude(schema), "n");

        assertThat(n).doesNotContainKeys("minimum", "maximum");
        assertThat(n.get("description").toString()).contains("at least 1").contains("at most 5");
    }

    @Test
    void arraySizesAreKeptOnlyWhenTheApiAllowsThem() {
        Map<String, Object> schema = object(props(
                "optional", array(string("x"), 0, 3),
                "atLeastOne", array(string("x"), 1, 1),
                "several", array(string("x"), 2, 3)));

        Map<String, Object> sanitized = JsonSchemas.sanitizeForClaude(schema);

        assertThat(child(sanitized, "optional")).containsEntry("minItems", 0).doesNotContainKey("maxItems");
        assertThat(child(sanitized, "optional").get("description").toString()).contains("at most 3 items");
        assertThat(child(sanitized, "atLeastOne")).containsEntry("minItems", 1).doesNotContainKey("maxItems");
        assertThat(child(sanitized, "several")).doesNotContainKeys("minItems", "maxItems");
        assertThat(child(sanitized, "several").get("description").toString())
                .contains("at least 2 items").contains("at most 3 items");
    }

    @Test
    void everyObjectForbidsExtraProperties() {
        Map<String, Object> inner = props("type", "object", "properties", props("a", string("a")),
                "required", List.of("a"));
        Map<String, Object> schema = props("type", "object", "properties",
                props("list", array(inner, 2), "inner", inner), "required", List.of("list", "inner"));

        Map<String, Object> sanitized = JsonSchemas.sanitizeForClaude(schema);

        assertThat(sanitized).containsEntry("additionalProperties", false);
        assertThat(child(sanitized, "inner")).containsEntry("additionalProperties", false);
        assertThat(asMap(child(sanitized, "list").get("items"))).containsEntry("additionalProperties", false);
    }

    @Test
    void unsupportedCombinatorsAreDropped() {
        Map<String, Object> schema = object(props("x", props("type", "string", "oneOf", List.of(), "not", Map.of(),
                "multipleOf", 2)));

        assertThat(child(JsonSchemas.sanitizeForClaude(schema), "x")).containsOnlyKeys("type");
    }

    @Test
    void enumsAndRequiredAreKeptInOrder() {
        Map<String, Object> schema = object(props("topic", oneOf(List.of("B", "A"), "Topic"),
                "score", integerBetween(0, 2, "Score")));

        Map<String, Object> sanitized = JsonSchemas.sanitizeForClaude(schema);

        assertThat(child(sanitized, "topic")).containsEntry("enum", List.of("B", "A"));
        assertThat(child(sanitized, "score")).containsEntry("enum", List.of(0, 1, 2));
        assertThat(sanitized).containsEntry("required", List.of("topic", "score"));
        assertThat(asMap(sanitized.get("properties")).keySet()).containsExactly("topic", "score");
    }

    @Test
    void theOriginalSchemaIsNotChanged() {
        Map<String, Object> schema = object(props("title", string("The title", 3, 400),
                "list", array(string("x"), 2, 3)));
        String before = schema.toString();

        Map<String, Object> sanitized = JsonSchemas.sanitizeForClaude(schema);

        assertThat(schema.toString()).isEqualTo(before);
        assertThat(sanitized).isNotSameAs(schema);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        return (Map<String, Object>) value;
    }
}
