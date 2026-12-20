package interviewer.inw.llm;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

/** {@link LlmClient} in stream-json mode: usage figures, the fallback to json and the error types. */
class LlmClientUsageTest {

    private static final Instant NOW = Instant.parse("2026-12-19T10:00:00Z");
    private static final long RESETS = NOW.plus(Duration.ofHours(2)).getEpochSecond();
    private static final Map<String, Object> SCHEMA = Map.of("type", "object", "properties",
            Map.of("answer", Map.of("type", "string")));
    private static final LlmClient.Prompt PROMPT = new LlmClient.Prompt("system", "user text", "test", SCHEMA, 100);

    private static final String SYSTEM_LINE = "{\"type\":\"system\",\"subtype\":\"init\",\"model\":\"m\"}";
    private static final String ASSISTANT_LINE = "{\"type\":\"assistant\",\"message\":{\"content\":[]}}";
    private static final String RESULT_LINE = """
            {"type":"result","subtype":"success","is_error":false,"stop_reason":"end_turn","duration_ms":10,\
            "total_cost_usd":2.0,"result":"x","structured_output":{"answer":"structured"},\
            "usage":{"input_tokens":1,"output_tokens":2}}""";
    private static final String RATE_LINE = """
            {"type":"rate_limit_event","rate_limit_info":{"rateLimitType":"five_hour","utilization":0.42,\
            "resetsAt":%d,"status":"allowed"}}""".formatted(RESETS);

    private final UsageMonitorTest.TestClock clock = new UsageMonitorTest.TestClock(NOW);
    private final List<CommandRunner.Request> requests = new CopyOnWriteArrayList<>();
    private final List<CommandRunner.Result> outputs = new ArrayList<>();

    private static String lines(String... lines) {
        return String.join("\n", lines) + "\n";
    }

    private static CommandRunner.Result ok(String stdout) {
        return new CommandRunner.Result(0, stdout, "", false);
    }

    private LlmClient client(UsageMonitor monitor, boolean stream, CommandRunner.Result... results) {
        outputs.addAll(List.of(results));
        return new LlmClient("claude", "test-model", Duration.ofSeconds(5), Duration.ZERO, Duration.ofSeconds(5),
                request -> {
                    requests.add(request);
                    return outputs.remove(0);
                }, duration -> { }, 1, monitor, stream);
    }

    private static boolean usesStream(CommandRunner.Request request) {
        return request.command().containsAll(List.of("stream-json", "--verbose"));
    }

    @Test
    void streamModeAsksForStreamJsonAndReadsTheLastResultLine() {
        UsageMonitor monitor = new UsageMonitor(clock, 0);
        LlmClient client = client(monitor, true, ok(lines(SYSTEM_LINE, RATE_LINE, ASSISTANT_LINE, RESULT_LINE)));

        String answer = client.chatJson(PROMPT);

        assertThat(answer).isEqualTo("{\"answer\":\"structured\"}");
        assertThat(requests.get(0).command()).containsSequence("--output-format", "stream-json", "--verbose");
        UsageMonitor.Snapshot snapshot = monitor.snapshot();
        assertThat(snapshot.source()).isEqualTo(UsageMonitor.Source.CLI);
        assertThat(snapshot.highest()).isCloseTo(0.42, within(1e-9));
        assertThat(snapshot.windows().get(0).name()).isEqualTo("five_hour");
        assertThat(snapshot.windows().get(0).resetsAt()).isEqualTo(Instant.ofEpochSecond(RESETS));
    }

    @Test
    void perWindowEventsAreReadToo() {
        UsageMonitor monitor = new UsageMonitor(clock, 0);
        String event = """
                {"type":"rate_limit_event","rate_limit_info":{"five_hour":{"utilization":0.81,"resetsAt":%d},\
                "seven_day":{"utilization":0.30,"resetsAt":%d}}}""".formatted(RESETS, RESETS);

        client(monitor, true, ok(lines(SYSTEM_LINE, event, RESULT_LINE))).chatJson(PROMPT);

        assertThat(monitor.snapshot().highest()).isCloseTo(0.81, within(1e-9));
        assertThat(monitor.snapshot().blockingWindow()).isEqualTo("five_hour");
    }

    @Test
    void theCostOfACallFeedsTheEstimate() {
        UsageMonitor monitor = new UsageMonitor(clock, 10);

        client(monitor, true, ok(lines(SYSTEM_LINE, RESULT_LINE))).chatJson(PROMPT);

        assertThat(monitor.snapshot().source()).isEqualTo(UsageMonitor.Source.ESTIMATE);
        assertThat(monitor.snapshot().highest()).isCloseTo(0.2, within(1e-9));
    }

    @Test
    void theCostIsAlsoRecordedInJsonMode() {
        UsageMonitor monitor = new UsageMonitor(clock, 10);

        client(monitor, false, ok(RESULT_LINE)).chatJson(PROMPT);

        assertThat(requests.get(0).command()).containsSequence("--output-format", "json")
                .doesNotContain("stream-json", "--verbose");
        assertThat(monitor.snapshot().highest()).isCloseTo(0.2, within(1e-9));
    }

    @Test
    void aMalformedRateLimitEventIsIgnoredAndTheCallStillSucceeds() {
        UsageMonitor monitor = new UsageMonitor(clock, 0);
        String broken = "{\"type\":\"rate_limit_event\",\"rate_limit_info\":{\"rateLimitType\":\"five_hour\","
                + "\"utilization\":\"lots\"}}";

        String answer = client(monitor, true, ok(lines(SYSTEM_LINE, broken, "not json at all", "{\"type\":",
                "{\"type\":\"rate_limit_event\"}", RESULT_LINE))).chatJson(PROMPT);

        assertThat(answer).contains("structured");
        assertThat(monitor.sawCliObservation()).isFalse();
    }

    @Test
    void aSingleResultObjectWithoutATypeIsStillAccepted() {
        String oldStyle = """
                {"subtype": "success", "is_error": false, "stop_reason": "end_turn",
                 "structured_output": {"answer": "structured"}}""";

        assertThat(client(UsageMonitor.disabled(), true, ok(oldStyle)).chatJson(PROMPT)).contains("structured");
        assertThat(requests).hasSize(1);
    }

    @Test
    void noResultInStreamModeRepeatsTheRequestInJsonModeAndStaysThere() {
        UsageMonitor monitor = new UsageMonitor(clock, 0);
        LlmClient client = client(monitor, true,
                ok(lines(SYSTEM_LINE, RATE_LINE, ASSISTANT_LINE)), ok(RESULT_LINE), ok(RESULT_LINE));

        String first = client.chatJson(PROMPT);
        String second = client.chatJson(PROMPT);

        assertThat(first).contains("structured");
        assertThat(second).contains("structured");
        assertThat(requests).hasSize(3);
        assertThat(usesStream(requests.get(0))).isTrue();
        assertThat(usesStream(requests.get(1))).isFalse();
        assertThat(requests.get(1).command()).containsSequence("--output-format", "json");
        assertThat(usesStream(requests.get(2))).isFalse();
        // What the broken stream still told us is kept.
        assertThat(monitor.sawCliObservation()).isTrue();
    }

    @Test
    void aFailingStreamRunIsNotMistakenForABrokenStream() {
        CommandRunner.Result crashed = new CommandRunner.Result(1, "", "boom", false);

        assertThatThrownBy(() -> client(UsageMonitor.disabled(), true, crashed, ok(RESULT_LINE)).chatJson(PROMPT))
                .isInstanceOf(LlmException.class).hasMessageContaining("no readable answer");
        assertThat(requests).hasSize(1);
    }

    @Test
    void emptyOutputWithExitZeroRepeatsOnlyThatRequestInJsonModeAndKeepsStreaming() {
        LlmClient client = client(UsageMonitor.disabled(), true,
                ok(""), ok(RESULT_LINE), ok(lines(SYSTEM_LINE, RESULT_LINE)));

        assertThat(client.chatJson(PROMPT)).contains("structured");
        assertThat(client.chatJson(PROMPT)).contains("structured");

        assertThat(requests).hasSize(3);
        assertThat(usesStream(requests.get(0))).isTrue();
        assertThat(usesStream(requests.get(1))).isFalse();
        // Empty output proves nothing about the stream, so the next request streams again.
        assertThat(usesStream(requests.get(2))).isTrue();
    }

    @Test
    void emptyOutputInJsonModeToo_failsWithoutLooping() {
        assertThatThrownBy(() -> client(UsageMonitor.disabled(), true, ok(""), ok("")).chatJson(PROMPT))
                .isInstanceOf(LlmException.class).hasMessageContaining("no readable answer");
        assertThat(requests).hasSize(2);
    }

    @Test
    void streamStdoutIsNotSearchedForUsageLimitOrSignInHints() {
        // The event log quotes words that look like a limit or a sign-in problem; only stderr may decide.
        String noisy = lines("{\"type\":\"assistant\",\"text\":\"usage limit reached, resets soon, run /login\"}");

        assertThatThrownBy(() -> client(UsageMonitor.disabled(), true,
                new CommandRunner.Result(1, noisy, "boom", false)).chatJson(PROMPT))
                .isNotInstanceOf(LlmUsageLimitException.class).isNotInstanceOf(LlmNotSignedInException.class)
                .hasMessageContaining("no readable answer");
    }

    @Test
    void streamStderrStillDecidesUsageLimitAndSignIn() {
        assertThatThrownBy(() -> client(UsageMonitor.disabled(), true,
                new CommandRunner.Result(1, lines(SYSTEM_LINE), "Claude AI usage limit reached", false))
                .chatJson(PROMPT)).isInstanceOf(LlmUsageLimitException.class);
        assertThatThrownBy(() -> client(UsageMonitor.disabled(), true,
                new CommandRunner.Result(1, lines(SYSTEM_LINE), "Please run /login", false))
                .chatJson(PROMPT)).isInstanceOf(LlmNotSignedInException.class);
    }

    private static String errorResult(int status, String text) {
        return """
                {"type":"result","subtype":"success","is_error":true,"api_error_status":%s,"result":"%s"}"""
                .formatted(status == 0 ? "null" : status, text);
    }

    @Test
    void aUsageLimitIsItsOwnExceptionType() {
        String stdout = lines(SYSTEM_LINE, errorResult(429, "You've hit your usage limit. Resets at 5pm."));

        assertThatThrownBy(() -> client(UsageMonitor.disabled(), true, ok(stdout)).chatJson(PROMPT))
                .isInstanceOf(LlmUsageLimitException.class).isInstanceOf(LlmException.class)
                .hasMessage("Your Claude usage limit has been reached. Try again after it resets.");
        assertThat(requests).hasSize(1);
    }

    @Test
    void aUsageLimitOnStderrIsItsOwnExceptionType() {
        assertThatThrownBy(() -> client(UsageMonitor.disabled(), false,
                new CommandRunner.Result(1, "", "Claude AI usage limit reached", false)).chatJson(PROMPT))
                .isInstanceOf(LlmUsageLimitException.class);
    }

    @Test
    void rateLimitingAfterTheRetriesIsItsOwnExceptionType() {
        String limited = lines(errorResult(429, "rate"));

        assertThatThrownBy(() -> client(UsageMonitor.disabled(), true, ok(limited), ok(limited), ok(limited))
                .chatJson(PROMPT)).isInstanceOf(LlmRateLimitedException.class)
                .hasMessage("Claude is rate limiting requests. Please try again shortly.");
        assertThat(requests).hasSize(3);
    }

    @Test
    void notBeingSignedInIsItsOwnExceptionType() {
        String stdout = lines(errorResult(0, "Not logged in - Please run /login"));

        assertThatThrownBy(() -> client(UsageMonitor.disabled(), true, ok(stdout)).chatJson(PROMPT))
                .isInstanceOf(LlmNotSignedInException.class)
                .hasMessage("Claude is not signed in. Run `claude` once and sign in (/login).");
        assertThatThrownBy(() -> client(UsageMonitor.disabled(), false,
                new CommandRunner.Result(1, "", "Please run /login", false)).chatJson(PROMPT))
                .isInstanceOf(LlmNotSignedInException.class);
    }

    @Test
    void parseStreamKeepsTheLastResultAndEveryRateLimitInfo() {
        LlmClient client = client(UsageMonitor.disabled(), true);
        String first = "{\"type\":\"result\",\"subtype\":\"success\",\"result\":\"first\"}";

        LlmClient.StreamResult parsed = client.parseStream(lines(RATE_LINE, first, RATE_LINE, RESULT_LINE));

        assertThat(parsed.rateLimitInfos()).hasSize(2);
        assertThat(parsed.result().path("total_cost_usd").asDouble()).isEqualTo(2.0);
        assertThat(client.parseStream("").result()).isNull();
        assertThat(client.parseStream(lines(SYSTEM_LINE, ASSISTANT_LINE)).result()).isNull();
    }
}
