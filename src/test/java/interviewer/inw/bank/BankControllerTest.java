package interviewer.inw.bank;

import interviewer.inw.assessment.Seniority;
import interviewer.inw.llm.LlmException;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BankControllerTest {

    private static final List<String> SECRET_FIELDS = List.of("harness", "referenceSolution", "testCases",
            "correctAnswer", "wrongAnswers", "starterCode", "explanation");

    private final JsonMapper mapper = JsonMapper.builder().build();
    private final BankMultipleChoiceRepository mc = mock(BankMultipleChoiceRepository.class);
    private final BankCodingQuestionRepository coding = mock(BankCodingQuestionRepository.class);
    private final BankController controller = new BankController(
            new QuestionBank(mc, coding, Clock.systemUTC(), "test-model"), mock(BankGenerationService.class));

    @Test
    void anEmptyBankGivesZerosForAllThreeLevels() {
        when(mc.countByLevelGroupAndTopic()).thenReturn(Collections.emptyList());
        when(coding.countByLevelAndPattern()).thenReturn(Collections.emptyList());

        JsonNode json = mapper.valueToTree(controller.stats());

        assertThat(json.path("total").asInt()).isZero();
        assertThat(json.path("retired").asInt()).isZero();
        assertThat(json.path("levels")).hasSize(3);
        assertThat(json.path("levels").get(0).path("level").asString()).isEqualTo("junior");
        assertThat(json.path("levels").get(0).path("levelLabel").asString()).isEqualTo("Junior");
        assertThat(json.path("levels").get(1).path("levelLabel").asString()).isEqualTo("Mid-Level");
        assertThat(json.path("levels").get(2).path("groups").path("concept").asInt()).isZero();
    }

    private final BankGenerationService generation = mock(BankGenerationService.class);
    private final BankController generationController = new BankController(
            new QuestionBank(mc, coding, Clock.systemUTC(), "test-model"), generation);

    private static BankGenerationStatus status(BankRunState state) {
        return new BankGenerationStatus(state, null, null, null, null, null, null, 1L, null, null, null,
                new BankGenerationStatus.Usage("NONE", 80, null, null, null, List.of()));
    }

    @Test
    void startAnswers202WithTheStatusAndPassesTheOptionsOn() {
        when(generation.start(org.mockito.ArgumentMatchers.any())).thenReturn(status(BankRunState.RUNNING));

        ResponseEntity<?> response = generationController.start(new BankController.StartRequest(
                List.of("junior", " MID "), 20, null, true));

        assertThat(response.getStatusCode().value()).isEqualTo(202);
        org.mockito.ArgumentCaptor<BankRunOptions> captor = org.mockito.ArgumentCaptor.forClass(BankRunOptions.class);
        org.mockito.Mockito.verify(generation).start(captor.capture());
        assertThat(captor.getValue().levels()).containsExactly(Seniority.JUNIOR, Seniority.MID);
        assertThat(captor.getValue().targetMcPerLevel()).isEqualTo(20);
        assertThat(captor.getValue().targetCodingPerLevel()).isNull();
        assertThat(captor.getValue().acknowledgeNoGauge()).isTrue();
    }

    @Test
    void anUnknownOrMissingLevelIsA400WithAMessage() {
        for (BankController.StartRequest request : new BankController.StartRequest[] {null,
                new BankController.StartRequest(null, null, null, null),
                new BankController.StartRequest(List.of(), null, null, null),
                new BankController.StartRequest(List.of("expert"), null, null, null)}) {
            try {
                generationController.start(request);
                org.assertj.core.api.Assertions.fail("expected a refusal");
            } catch (BankStartException e) {
                ResponseEntity<?> response = generationController.handleRefused(e);
                assertThat(response.getStatusCode().value()).isEqualTo(400);
                assertThat(mapper.valueToTree(response.getBody()).path("message").asString()).isNotBlank();
            }
        }
    }

    @Test
    void aRefusalCarriesTheCodeAndTheResetTime() {
        ResponseEntity<?> response = generationController.handleRefused(
                new BankStartException(409, "USAGE_THRESHOLD", "Claude usage is at 83% (limit 80%).", 1766110000000L));

        JsonNode json = mapper.valueToTree(response.getBody());
        assertThat(response.getStatusCode().value()).isEqualTo(409);
        assertThat(json.path("code").asString()).isEqualTo("USAGE_THRESHOLD");
        assertThat(json.path("resetsAt").asLong()).isEqualTo(1766110000000L);

        JsonNode plain = mapper.valueToTree(generationController.handleRefused(
                new BankStartException(409, "ALREADY_RUNNING", "The generator is already running.")).getBody());
        assertThat(plain.has("resetsAt")).isFalse();
        assertThat(generationController.handleRefused(new BankStartException(403, "DISABLED", "off"))
                .getStatusCode().value()).isEqualTo(403);
    }

    @Test
    void aMissingClaudeCommandIsA502() {
        ResponseEntity<?> response = generationController.handleLlmError(new LlmException("not found"));

        assertThat(response.getStatusCode().value()).isEqualTo(502);
        assertThat(mapper.valueToTree(response.getBody()).path("message").asString()).isEqualTo("not found");
    }

    @Test
    void stopAnswers202WhileStoppingAndOtherwise200() {
        when(generation.stop()).thenReturn(status(BankRunState.STOPPING), status(BankRunState.IDLE));

        assertThat(generationController.stop().getStatusCode().value()).isEqualTo(202);
        assertThat(generationController.stop().getStatusCode().value()).isEqualTo(200);
    }

    @Test
    void theStatusJsonHasNoQuestionContent() {
        when(generation.status()).thenReturn(status(BankRunState.IDLE));

        String text = mapper.writeValueAsString(generationController.generationStatus());

        for (String field : SECRET_FIELDS) {
            assertThat(text).as(field).doesNotContain("\"" + field + "\"");
        }
        assertThat(mapper.readTree(text).path("state").asString()).isEqualTo("IDLE");
    }

    @Test
    void theJsonHasCountsOnlyAndNoQuestionContent() {
        when(mc.countByLevelGroupAndTopic()).thenReturn(Collections.singletonList(
                new Object[] {Seniority.MID, "code", "Collections", 5L}));
        when(coding.countByLevelAndPattern()).thenReturn(Collections.singletonList(
                new Object[] {Seniority.MID, "Stack", 2L}));

        String text = mapper.writeValueAsString(controller.stats());
        JsonNode json = mapper.readTree(text);

        for (String field : SECRET_FIELDS) {
            assertThat(text).as(field).doesNotContain("\"" + field + "\"");
        }
        JsonNode mid = json.path("levels").get(1);
        assertThat(mid.path("mc").asInt()).isEqualTo(5);
        assertThat(mid.path("coding").asInt()).isEqualTo(2);
        assertThat(mid.path("groups").path("code").asInt()).isEqualTo(5);
        assertThat(mid.path("topics").get(0).path("topic").asString()).isEqualTo("Collections");
        assertThat(mid.path("patterns").get(0).path("count").asInt()).isEqualTo(2);
        assertThat(json.path("total").asInt()).isEqualTo(7);
    }
}
