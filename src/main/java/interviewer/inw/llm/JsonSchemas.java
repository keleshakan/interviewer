package interviewer.inw.llm;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

/**
 * Small builders for the JSON schemas sent as {@code response_format}. LM Studio turns a schema into a grammar,
 * so the model can only produce JSON of that exact shape. Property order matters: the model writes fields in order.
 */
public final class JsonSchemas {

    private JsonSchemas() {
    }

    /** An ordered map from alternating keys and values. */
    public static Map<String, Object> props(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put((String) keyValues[i], keyValues[i + 1]);
        }
        return map;
    }

    /** An object where every property is required and no other properties are allowed. */
    public static Map<String, Object> object(Map<String, Object> properties) {
        return props("type", "object", "properties", properties,
                "required", List.copyOf(properties.keySet()), "additionalProperties", false);
    }

    public static Map<String, Object> array(Map<String, Object> items, int exactSize) {
        return array(items, exactSize, exactSize);
    }

    public static Map<String, Object> array(Map<String, Object> items, int minSize, int maxSize) {
        return props("type", "array", "items", items, "minItems", minSize, "maxItems", maxSize);
    }

    public static Map<String, Object> string(String description) {
        return props("type", "string", "description", description);
    }

    /** A string of at least {@code minLength} characters, so the model cannot leave it empty. */
    public static Map<String, Object> string(String description, int minLength) {
        return props("type", "string", "description", description, "minLength", minLength);
    }

    /**
     * A string of {@code minLength..maxLength} characters. The upper bound stops a model that gets stuck repeating
     * itself: the grammar makes it close the string there instead of filling the whole context.
     */
    public static Map<String, Object> string(String description, int minLength, int maxLength) {
        return props("type", "string", "description", description, "minLength", minLength, "maxLength", maxLength);
    }

    public static Map<String, Object> bool(String description) {
        return props("type", "boolean", "description", description);
    }

    /** A string restricted to the given values. */
    public static Map<String, Object> oneOf(List<String> values, String description) {
        return props("type", "string", "enum", values, "description", description);
    }

    /** An integer restricted to {@code min..max}; an enum works with every grammar backend, unlike minimum/maximum. */
    public static Map<String, Object> integerBetween(int min, int max, String description) {
        List<Integer> values = IntStream.rangeClosed(min, max).boxed().toList();
        return props("type", "integer", "enum", values, "description", description);
    }
}
