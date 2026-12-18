package interviewer.inw.llm;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

/**
 * Small builders for the JSON schemas sent as {@code output_config.format}. The schema makes the model answer with
 * JSON of that shape. Property order matters: the model writes fields in order. Claude does not enforce every
 * keyword, so {@link #sanitizeForClaude} turns the unsupported ones into sentences of the description.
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

    /** A string of at least {@code minLength} characters; Claude is told so in the description. */
    public static Map<String, Object> string(String description, int minLength) {
        return props("type", "string", "description", description, "minLength", minLength);
    }

    /**
     * A string of {@code minLength..maxLength} characters. The API ignores the bounds, so they only reach the model
     * as a sentence in the description; the Java checks on the answer do the enforcing.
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

    /** An integer restricted to {@code min..max}; an enum is supported by the API, unlike minimum/maximum. */
    public static Map<String, Object> integerBetween(int min, int max, String description) {
        List<Integer> values = IntStream.rangeClosed(min, max).boxed().toList();
        return props("type", "integer", "enum", values, "description", description);
    }

    /** Keys the Claude API rejects; the bounds among them are moved into the description, the rest are dropped. */
    private static final List<String> DROPPED = List.of("exclusiveMinimum", "exclusiveMaximum", "multipleOf", "oneOf",
            "not");

    /**
     * A deep copy of the schema that the Claude API accepts: unsupported keywords are removed and their limits
     * written into the field's description instead, and every object gets {@code additionalProperties: false}.
     * The original is not changed. The limits only guide the model; the code that reads the answer checks them.
     */
    public static Map<String, Object> sanitizeForClaude(Map<String, Object> schema) {
        return sanitizeNode(schema);
    }

    private static Map<String, Object> sanitizeNode(Map<String, Object> node) {
        Map<String, Object> copy = new LinkedHashMap<>();
        List<String> limits = new ArrayList<>();
        for (Map.Entry<String, Object> entry : node.entrySet()) {
            String key = entry.getKey();
            Object value = entry.getValue();
            switch (key) {
                case "properties", "$defs", "definitions" -> copy.put(key, sanitizeSchemaMap(value));
                case "items" -> copy.put(key, value instanceof Map<?, ?> m ? sanitizeNode(cast(m)) : value);
                case "anyOf", "allOf" -> copy.put(key, sanitizeSchemaList(value));
                case "additionalProperties" -> {
                    // Replaced below for objects; kept for anything else.
                    if (!"object".equals(node.get("type")) && !node.containsKey("properties")) {
                        copy.put(key, deepCopy(value));
                    }
                }
                case "minLength" -> limits.add("at least " + value + " characters");
                case "maxLength" -> limits.add("at most " + value + " characters");
                case "minimum" -> limits.add("at least " + value);
                case "maximum" -> limits.add("at most " + value);
                case "minItems" -> {
                    if (value instanceof Number n && n.intValue() <= 1) {
                        copy.put(key, value);
                    } else {
                        limits.add("at least " + value + " items");
                    }
                }
                case "maxItems" -> limits.add("at most " + value + " items");
                default -> {
                    if (!DROPPED.contains(key)) {
                        copy.put(key, deepCopy(value));
                    }
                }
            }
        }
        if ("object".equals(node.get("type")) || node.containsKey("properties")) {
            copy.put("additionalProperties", false);
        }
        if (!limits.isEmpty()) {
            String sentence = "Must have " + String.join(" and ", limits) + ".";
            String existing = copy.get("description") == null ? "" : copy.get("description").toString().strip();
            copy.put("description", existing.isEmpty() ? sentence
                    : existing + (existing.endsWith(".") ? " " : ". ") + sentence);
        }
        return copy;
    }

    private static Map<String, Object> sanitizeSchemaMap(Object value) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (value instanceof Map<?, ?> map) {
            for (Map.Entry<String, Object> entry : cast(map).entrySet()) {
                result.put(entry.getKey(), entry.getValue() instanceof Map<?, ?> m
                        ? sanitizeNode(cast(m)) : entry.getValue());
            }
        }
        return result;
    }

    private static List<Object> sanitizeSchemaList(Object value) {
        List<Object> result = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object element : list) {
                result.add(element instanceof Map<?, ?> m ? sanitizeNode(cast(m)) : element);
            }
        }
        return result;
    }

    private static Object deepCopy(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            cast(map).forEach((k, v) -> copy.put(k, deepCopy(v)));
            return copy;
        }
        if (value instanceof List<?> list) {
            return new ArrayList<>(list.stream().map(JsonSchemas::deepCopy).toList());
        }
        return value;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cast(Map<?, ?> map) {
        return (Map<String, Object>) map;
    }
}
