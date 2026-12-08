package interviewer.inw.llm;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;

/** Calls an OpenAI-compatible chat completions API (LM Studio by default) with JSON-schema constrained output. */
@Component
public class LlmClient {

    /**
     * One request to the model.
     *
     * @param schemaName short identifier of the schema, sent to the server
     * @param schema     JSON schema the answer must match, see {@link JsonSchemas}
     */
    public record Prompt(String system, String user, String schemaName, Map<String, Object> schema,
                         int maxTokens, double temperature) {
    }

    private static final Logger log = LoggerFactory.getLogger(LlmClient.class);

    /** LM Studio's error when parallel requests (e.g. from another program) together overflow the context. */
    private static final String CONTEXT_EXCEEDED = "Context size has been exceeded";
    private static final int MAX_ATTEMPTS = 2;

    /**
     * LM Studio answers several requests in parallel, but they share the model's context (8192 tokens by default):
     * an assessment being generated while an answer is graded can run out of it, and both fail. So this app sends
     * one request at a time; the others wait their turn.
     */
    private final Semaphore oneAtATime = new Semaphore(1, true);

    private final RestClient restClient;
    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private final String baseUrl;
    private final String model;

    public LlmClient(@Value("${llm.base-url}") String baseUrl,
                     @Value("${llm.model}") String model,
                     @Value("${llm.api-key}") String apiKey) {
        this.baseUrl = baseUrl;
        this.model = model;
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory();
        // A local 7B model can need several minutes for a full assessment.
        requestFactory.setReadTimeout(Duration.ofMinutes(10));
        this.restClient = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(requestFactory)
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                .build();
    }

    /** Sends the prompt and maps the model's JSON answer to {@code type}. */
    public <T> T chat(Prompt prompt, Class<T> type) {
        String content = chatJson(prompt);
        try {
            return jsonMapper.readValue(content, type);
        } catch (JacksonException e) {
            throw new LlmException("The model returned invalid JSON. Please try again.");
        }
    }

    /** Sends the prompt and returns the raw JSON text the model produced. */
    public String chatJson(Prompt prompt) {
        Map<String, Object> request = Map.of(
                "model", model,
                "messages", List.of(
                        Map.of("role", "system", "content", prompt.system()),
                        Map.of("role", "user", "content", prompt.user())),
                "temperature", prompt.temperature(),
                "max_tokens", prompt.maxTokens(),
                "response_format", Map.of(
                        "type", "json_schema",
                        "json_schema", Map.of("name", prompt.schemaName(), "strict", true, "schema", prompt.schema())));

        String responseBody = send(jsonMapper.writeValueAsString(request));

        JsonNode response;
        try {
            response = jsonMapper.readTree(responseBody);
        } catch (JacksonException e) {
            throw new LlmException("The LLM server returned an unreadable response.");
        }
        JsonNode choice = response.path("choices").path(0);
        String content = choice.path("message").path("content").asString("");
        if ("length".equals(choice.path("finish_reason").asString(""))) {
            // Usually the model got stuck repeating itself; the end of the answer shows where.
            JsonNode usage = response.path("usage");
            log.warn("The model's answer for '{}' was cut off after {} tokens (prompt: {} tokens). It ends with: {}",
                    prompt.schemaName(), usage.path("completion_tokens").asString("?"),
                    usage.path("prompt_tokens").asString("?"), tail(content));
            throw new LlmException("The model's answer was cut off. Please try again.");
        }
        if (content.isBlank()) {
            throw new LlmException("The model returned an empty answer. Please try again.");
        }
        return content;
    }

    /** Posts the request once no other request of this app is running (see {@link #oneAtATime}). */
    private String send(String requestJson) {
        try {
            oneAtATime.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LlmException("Interrupted while waiting for the LLM server.");
        }
        try {
            for (int attempt = 1; ; attempt++) {
                try {
                    return restClient.post()
                            .uri("/chat/completions")
                            .contentType(MediaType.APPLICATION_JSON)
                            .body(requestJson)
                            .retrieve()
                            .body(String.class);
                } catch (RestClientResponseException e) {
                    String body = e.getResponseBodyAsString();
                    if (!body.contains(CONTEXT_EXCEEDED)) {
                        throw new LlmException("The LLM server returned HTTP " + e.getStatusCode().value() + ": "
                                + abbreviate(body));
                    }
                    if (attempt == MAX_ATTEMPTS) {
                        throw new LlmException("The model ran out of context. Please try again. If it keeps "
                                + "happening, raise the model's context length in LM Studio (16384 or more).");
                    }
                    // Another program used the model at the same time and LM Studio stopped both requests,
                    // so the context is free again now.
                    log.warn("LM Studio ran out of context because another program used the model at the same "
                            + "time; trying again");
                }
            }
        } catch (ResourceAccessException e) {
            throw new LlmException("Cannot reach the LLM server at " + baseUrl
                    + ". Start the LM Studio server and load the model '" + model + "'.");
        } finally {
            oneAtATime.release();
        }
    }

    private static String abbreviate(String text) {
        return text.length() > 300 ? text.substring(0, 300) + "..." : text;
    }

    private static String tail(String text) {
        return text.length() > 200 ? "..." + text.substring(text.length() - 200) : text;
    }
}
