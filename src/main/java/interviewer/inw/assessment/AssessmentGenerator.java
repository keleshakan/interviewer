package interviewer.inw.assessment;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/** Generates assessments through an OpenAI-compatible chat completions API (LM Studio by default). */
@Service
public class AssessmentGenerator {

    private static final String SYSTEM_PROMPT = """
            You are a senior technical interviewer writing a programming assessment for a Java developer candidate.
            Questions must be original, unambiguous and appropriate for the given seniority level.
            Respond only with JSON matching the required schema.
            """;

    private final RestClient restClient;
    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private final String baseUrl;
    private final String model;

    public AssessmentGenerator(@Value("${llm.base-url}") String baseUrl,
                               @Value("${llm.model}") String model,
                               @Value("${llm.api-key}") String apiKey) {
        this.baseUrl = baseUrl;
        this.model = model;
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory();
        // A local 7B model can need several minutes for ~12 questions.
        requestFactory.setReadTimeout(Duration.ofMinutes(10));
        this.restClient = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(requestFactory)
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                .build();
    }

    public GeneratedAssessment generate(Seniority seniority) {
        String userPrompt = """
                Create a programming assessment for a %s Java developer (%s)

                It must contain:
                1. multipleChoiceQuestions: exactly 10 questions, each with exactly 4 options and exactly one correct option.
                   Cover a varied mix of topics: Java language features, collections, data structures, algorithms,
                   OOP and design patterns, exceptions, concurrency, testing, databases/SQL.
                   Spread the correct answers across positions 0, 1, 2 and 3; do not always use the same position.
                2. codingQuestion: one coding problem solvable in about 20-30 minutes, with an example and Java starter code.
                3. classicQuestion: one open-ended question answered in prose (for example a design decision or a trade-off),
                   plus 3-5 key points a strong answer should cover.
                """.formatted(seniority.label(), seniority.description());

        Map<String, Object> request = Map.of(
                "model", model,
                "messages", List.of(
                        Map.of("role", "system", "content", SYSTEM_PROMPT),
                        Map.of("role", "user", "content", userPrompt)),
                "temperature", 0.7,
                "max_tokens", 8000,
                "response_format", Map.of(
                        "type", "json_schema",
                        "json_schema", Map.of("name", "assessment", "strict", true, "schema", AssessmentSchema.SCHEMA)));

        String responseBody;
        try {
            responseBody = restClient.post()
                    .uri("/chat/completions")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(jsonMapper.writeValueAsString(request))
                    .retrieve()
                    .body(String.class);
        } catch (ResourceAccessException e) {
            throw new AssessmentGenerationException(
                    "Cannot reach the LLM server at " + baseUrl + ". Start the LM Studio server and load the model '" + model + "'.");
        } catch (RestClientResponseException e) {
            throw new AssessmentGenerationException("The LLM server returned HTTP " + e.getStatusCode().value() + ": "
                    + abbreviate(e.getResponseBodyAsString()));
        }

        try {
            JsonNode choice = jsonMapper.readTree(responseBody).path("choices").path(0);
            if ("length".equals(choice.path("finish_reason").asString(""))) {
                throw new AssessmentGenerationException("The model's answer was cut off. Please try again.");
            }
            String content = choice.path("message").path("content").asString("");
            if (content.isBlank()) {
                throw new AssessmentGenerationException("The model returned an empty answer. Please try again.");
            }
            GeneratedAssessment assessment = jsonMapper.readValue(content, GeneratedAssessment.class);
            validate(assessment);
            return assessment;
        } catch (JacksonException e) {
            throw new AssessmentGenerationException("The model returned invalid JSON. Please try again.");
        }
    }

    // The schema should already guarantee this; checked anyway in case the server ignores response_format.
    private void validate(GeneratedAssessment assessment) {
        if (assessment.multipleChoiceQuestions() == null || assessment.multipleChoiceQuestions().size() != 10
                || assessment.codingQuestion() == null || assessment.classicQuestion() == null) {
            throw new AssessmentGenerationException("The model returned an incomplete assessment. Please try again.");
        }
        for (GeneratedAssessment.MultipleChoiceQuestion q : assessment.multipleChoiceQuestions()) {
            if (q.options() == null || q.options().size() != 4 || q.correctOptionIndex() < 0 || q.correctOptionIndex() > 3) {
                throw new AssessmentGenerationException("The model returned a malformed question. Please try again.");
            }
        }
    }

    private static String abbreviate(String text) {
        return text.length() > 300 ? text.substring(0, 300) + "…" : text;
    }
}
