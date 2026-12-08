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
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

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

                Difficulty for this level:
                %s
                It must contain:
                1. multipleChoiceQuestions: exactly 10 questions, each on a different topic from this list:
                   %s.
                   Every question starts with a scenario: a short story about a realistic situation at work
                   (the system, what the team is trying to do, what was observed). Put code snippets on their own lines.
                   The question then asks something that can only be answered by reasoning about that scenario.
                   correctAnswer is the single correct answer and wrongAnswers are 3 plausible
                   but definitely incorrect answers. Double-check that correctAnswer really is correct.
                   The explanation must justify correctAnswer for this same question and must not mention
                   letters or positions, because the answers are shuffled before they are shown.
                2. codingQuestion: one coding problem with a story-based description, an example and Java starter code.
                3. classicQuestion: one open-ended question answered in prose, set in a described project situation,
                   plus 3-5 key points a strong answer should cover.
                """.formatted(seniority.label(), seniority.description(), seniority.guidance(),
                String.join(", ", AssessmentSchema.TOPICS));

        Map<String, Object> request = Map.of(
                "model", model,
                "messages", List.of(
                        Map.of("role", "system", "content", SYSTEM_PROMPT),
                        Map.of("role", "user", "content", userPrompt)),
                // Low temperature: factual accuracy matters more than variety here.
                "temperature", 0.3,
                // Scenarios make the answer long; the model's context length in LM Studio must fit this too.
                "max_tokens", 14000,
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
            LlmAssessment output = jsonMapper.readValue(content, LlmAssessment.class);
            validate(output);
            return toAssessment(output);
        } catch (JacksonException e) {
            throw new AssessmentGenerationException("The model returned invalid JSON. Please try again.");
        }
    }

    // The schema should already guarantee most of this; checked anyway in case the server ignores response_format.
    private void validate(LlmAssessment output) {
        if (output.multipleChoiceQuestions() == null || output.multipleChoiceQuestions().size() != 10
                || output.codingQuestion() == null || output.classicQuestion() == null) {
            throw new AssessmentGenerationException("The model returned an incomplete assessment. Please try again.");
        }
        for (LlmMultipleChoice q : output.multipleChoiceQuestions()) {
            if (!isValid(q)) {
                throw new AssessmentGenerationException("The model returned a malformed question. Please try again.");
            }
        }
    }

    private static boolean isValid(LlmMultipleChoice q) {
        if (q.correctAnswer() == null || q.correctAnswer().isBlank()
                || q.wrongAnswers() == null || q.wrongAnswers().size() != 3) {
            return false;
        }
        Set<String> distinct = new HashSet<>();
        distinct.add(normalize(q.correctAnswer()));
        for (String wrong : q.wrongAnswers()) {
            if (wrong == null || wrong.isBlank() || !distinct.add(normalize(wrong))) {
                return false;
            }
        }
        return true;
    }

    private static String normalize(String answer) {
        return answer.trim().toLowerCase(Locale.ROOT);
    }

    /** Shuffles each question's answers, so the correct position is random and always matches the answer text. */
    private static GeneratedAssessment toAssessment(LlmAssessment output) {
        List<GeneratedAssessment.MultipleChoiceQuestion> questions = output.multipleChoiceQuestions().stream()
                .map(q -> {
                    List<String> options = new ArrayList<>(q.wrongAnswers());
                    options.add(q.correctAnswer());
                    Collections.shuffle(options);
                    return new GeneratedAssessment.MultipleChoiceQuestion(q.topic(), q.scenario(), q.question(), options,
                            options.indexOf(q.correctAnswer()), q.explanation());
                })
                .toList();
        return new GeneratedAssessment(questions, output.codingQuestion(), output.classicQuestion());
    }

    /** The JSON shape the LLM must return; must stay in sync with {@link AssessmentSchema}. */
    record LlmAssessment(
            List<LlmMultipleChoice> multipleChoiceQuestions,
            GeneratedAssessment.CodingQuestion codingQuestion,
            GeneratedAssessment.ClassicQuestion classicQuestion
    ) {
    }

    record LlmMultipleChoice(
            String topic,
            String scenario,
            String question,
            String correctAnswer,
            List<String> wrongAnswers,
            String explanation
    ) {
    }

    private static String abbreviate(String text) {
        return text.length() > 300 ? text.substring(0, 300) + "â€¦" : text;
    }
}
