package interviewer.inw.assessment;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * JSON schema sent as {@code response_format}. LM Studio turns it into a grammar, so the model can only
 * produce JSON of this exact shape (including exactly 10 questions and 4 options each).
 * Property order matters: the model writes fields in this order.
 */
final class AssessmentSchema {

    /**
     * Fixed topic names, so results can be grouped by topic on the "Learn from Mistakes" page
     * (free text gives "Concurrency", "Java Concurrency", "Multithreading", ...). Declared before SCHEMA, which uses it.
     */
    static final List<String> TOPICS = List.of(
            "Java Language", "Collections", "Data Structures & Algorithms", "OOP & Design Patterns", "Exceptions",
            "Concurrency", "JVM & Performance", "Testing", "Databases & SQL", "Spring & Hibernate", "System Design");

    static final Map<String, Object> SCHEMA = object(props(
            "multipleChoiceQuestions", array(object(props(
                    "topic", props("type", "string", "enum", TOPICS, "description", "The topic this question tests"),
                    // Required, so the grammar forces the model to write a story before every question.
                    "scenario", string("A realistic workplace story that sets up the question, code snippets on their own lines"),
                    "question", string("The question about the scenario"),
                    // The server shuffles these into 4 options, so the model never has to pick an index.
                    "correctAnswer", string("The single correct answer, without a letter prefix"),
                    "wrongAnswers", array(string("A plausible but definitely incorrect answer, without a letter prefix"), 3),
                    "explanation", string("Why correctAnswer is right for this question; never mention letters or positions")
            )), 10),
            "codingQuestion", object(props(
                    "title", string("Problem title"),
                    "description", string("Full problem statement"),
                    "exampleInput", string("Example input"),
                    "exampleOutput", string("Expected output for the example input"),
                    "constraints", string("Input size limits and other constraints"),
                    "starterCode", string("Java starter code: a class with an empty method to implement")
            )),
            "classicQuestion", object(props(
                    "question", string("Open-ended question answered in prose"),
                    "expectedPoints", Map.of("type", "array", "items", string("A key point a strong answer covers"),
                            "minItems", 3, "maxItems", 5)
            ))
    ));

    private AssessmentSchema() {
    }

    private static Map<String, Object> props(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put((String) keyValues[i], keyValues[i + 1]);
        }
        return map;
    }

    private static Map<String, Object> object(Map<String, Object> properties) {
        return props("type", "object", "properties", properties,
                "required", List.copyOf(properties.keySet()), "additionalProperties", false);
    }

    private static Map<String, Object> array(Map<String, Object> items, int exactSize) {
        return props("type", "array", "items", items, "minItems", exactSize, "maxItems", exactSize);
    }

    private static Map<String, Object> string(String description) {
        return props("type", "string", "description", description);
    }
}
