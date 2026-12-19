package interviewer.inw.llm;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Runs {@link LlmClient} against a fake command runner, so no real claude process is started. */
class LlmClientTest {

    private static final String OK = """
            {"type": "result", "subtype": "success", "is_error": false, "api_error_status": null,
             "stop_reason": "end_turn", "duration_ms": 1200, "result": "{\\"answer\\": \\"text\\"}",
             "structured_output": {"answer": "structured"},
             "usage": {"input_tokens": 10, "output_tokens": 5}}""";
    private static final Map<String, Object> SCHEMA = Map.of("type", "object", "properties",
            Map.of("answer", Map.of("type", "string", "minLength", 1, "maxLength", 50)));
    private static final LlmClient.Prompt PROMPT = new LlmClient.Prompt("system", "user text", "test", SCHEMA, 100);

    private final JsonMapper mapper = JsonMapper.builder().build();
    private final List<CommandRunner.Request> requests = new CopyOnWriteArrayList<>();
    private final List<Object> outputs = new ArrayList<>();
    private final List<Duration> sleeps = new CopyOnWriteArrayList<>();
    private final ExecutorService executor = Executors.newCachedThreadPool();

    @AfterEach
    void cleanUp() {
        Thread.interrupted();
        executor.shutdownNow();
    }

    private static CommandRunner.Result ok(String stdout) {
        return new CommandRunner.Result(0, stdout, "", false);
    }

    private static CommandRunner.Result failure(int status, String message) {
        return new CommandRunner.Result(1, """
                {"subtype": "success", "is_error": true, "api_error_status": %s, "terminal_reason": "api_error",
                 "result": "%s"}""".formatted(status == 0 ? "null" : status, message), "", false);
    }

    /** Answers each call with the next queued result; a queued exception is thrown instead. */
    private LlmClient clientAnswering(Object... results) {
        outputs.addAll(List.of(results));
        return new LlmClient("claude", "test-model", Duration.ofSeconds(5), request -> {
            requests.add(request);
            Object next = outputs.remove(0);
            if (next instanceof IOException e) {
                throw e;
            }
            if (next instanceof InterruptedException e) {
                throw e;
            }
            return (CommandRunner.Result) next;
        }, sleeps::add);
    }

    @Test
    void passesTheDocumentedArgumentsAndPromptOnStdin() {
        LlmClient client = clientAnswering(ok(OK));

        client.chatJson(PROMPT);

        CommandRunner.Request request = requests.get(0);
        List<String> args = request.command();
        assertThat(args).startsWith("claude", "-p").containsSequence("--output-format", "json")
                .containsSequence("--model", "test-model").containsSequence("--tools", "")
                .containsSequence("--setting-sources", "").containsSequence("--permission-prompts", "none")
                .contains("--no-session-persistence", "--strict-mcp-config", "--restricted", "--safe-mode",
                        "--disable-slash-commands", "--system-prompt-file");
        assertThat(request.stdin()).isEqualTo("user text");
        assertThat(request.extraEnv()).containsEntry("CLAUDE_CODE_MAX_OUTPUT_TOKENS", "100")
                .containsEntry("MAX_THINKING_TOKENS", "0");
        assertThat(request.timeout()).isEqualTo(Duration.ofSeconds(5));
        // Not the project folder, so its CLAUDE.md and agent files are not loaded.
        assertThat(request.workDir().toAbsolutePath()).isNotEqualTo(java.nio.file.Path.of("").toAbsolutePath());
    }

    @Test
    void escapesQuotesTheWayTheWindowsRuntimeExpects() {
        assertThat(LlmClient.escapeQuotesForWindows("{\"a\":\"b\"}")).isEqualTo("{\\\"a\\\":\\\"b\\\"}");
        // A JSON-escaped quote inside a string: backslash + quote becomes two backslashes + backslash + quote.
        assertThat(LlmClient.escapeQuotesForWindows("\\\"")).isEqualTo("\\\\\\\"");
        assertThat(LlmClient.escapeQuotesForWindows("a\\nb")).isEqualTo("a\\nb");
    }

    @Test
    void sendsTheSanitizedSchemaInline() {
        clientAnswering(ok(OK)).chatJson(PROMPT);

        List<String> args = requests.get(0).command();
        String sent = args.get(args.indexOf("--json-schema") + 1);
        // On Windows the quotes are escaped for the command line; undo that to read the JSON back.
        JsonNode schema = mapper.readTree(java.io.File.separatorChar == 92 ? sent.replace("\\\"", "\"") : sent);
        assertThat(schema.path("properties").path("answer").path("type").asString()).isEqualTo("string");
        // The API ignores length bounds, so sanitizeForClaude removes them.
        assertThat(schema.path("properties").path("answer").has("maxLength")).isFalse();
    }

    @Test
    void hidesCredentialVariablesFromTheCli() {
        clientAnswering(ok(OK)).chatJson(PROMPT);

        assertThat(requests.get(0).unsetEnv()).allSatisfy(name -> assertThat(name.toUpperCase())
                .startsWith("ANTHROPIC_"));
    }

    @Test
    void realRunnerRemovesCredentialVariablesFromTheProcessEnvironment() throws Exception {
        // A variable set in this test only, named like a credential, must not reach the child process.
        String name = "ANTHROPIC_TEST_FAKE_KEY";
        CommandRunner.Request request = new CommandRunner.Request(List.of(javaBinary(), "-cp",
                System.getProperty("java.class.path"), EnvPrinter.class.getName(), name),
                Map.of(name.toLowerCase(), "secret"), java.util.Set.of(name), java.nio.file.Path.of("").toAbsolutePath(),
                "", Duration.ofSeconds(30));

        CommandRunner.Result result = new ProcessCommandRunner().run(request);

        assertThat(result.stdout().strip()).isEqualTo("unset");
    }

    /** Prints whether the named environment variable is visible. */
    public static class EnvPrinter {
        public static void main(String[] args) {
            System.out.println(System.getenv(args[0]) == null ? "unset" : "set");
        }
    }

    @Test
    void systemPromptAlwaysGoesThroughAFile() {
        String longSystem = "x".repeat(9_000);

        clientAnswering(ok(OK)).chatJson(new LlmClient.Prompt(longSystem, "u", "test", SCHEMA, 100));

        assertThat(requests.get(0).command()).contains("--system-prompt-file").doesNotContain(longSystem);
    }

    @Test
    void usesTheInstalledCliWhenItIsNotOnThePath(@org.junit.jupiter.api.io.TempDir java.nio.file.Path home)
            throws IOException {
        java.nio.file.Path bin = java.nio.file.Files.createDirectories(home.resolve(".local").resolve("bin"));
        String file = java.io.File.separatorChar == 92 ? "claude.exe" : "claude";
        java.nio.file.Path installed = java.nio.file.Files.createFile(bin.resolve(file));

        assertThat(LlmClient.resolve("claude", "", home)).isEqualTo(installed.toString());
        assertThat(LlmClient.resolve("claude", home.resolve(".local").resolve("bin").toString(), home))
                .isEqualTo("claude");
        assertThat(LlmClient.resolve("claude", "", home.resolve("nowhere"))).isEqualTo("claude");
        assertThat(LlmClient.resolve("/opt/claude", "", home)).isEqualTo("/opt/claude");
    }

    @Test
    void prefersStructuredOutput() {
        assertThat(clientAnswering(ok(OK)).chatJson(PROMPT)).isEqualTo("{\"answer\":\"structured\"}");
    }

    @Test
    void fallsBackToTheResultText() {
        String noStructured = """
                {"subtype": "success", "is_error": false, "stop_reason": "end_turn", "result": "{\\"answer\\": \\"text\\"}"}""";

        assertThat(clientAnswering(ok(noStructured)).chatJson(PROMPT)).isEqualTo("{\"answer\": \"text\"}");
    }

    private record Answer(String answer) {
    }

    @Test
    void mapsTheAnswerToAType() {
        assertThat(clientAnswering(ok(OK)).chat(PROMPT, Answer.class)).isEqualTo(new Answer("structured"));
    }

    @Test
    void reportsInvalidJson() {
        String text = """
                {"subtype": "success", "is_error": false, "result": "not json"}""";

        assertThatThrownBy(() -> clientAnswering(ok(text)).chat(PROMPT, Answer.class))
                .isInstanceOf(LlmException.class).hasMessageContaining("invalid JSON");
    }

    @Test
    void reportsAnEmptyAnswer() {
        String empty = """
                {"subtype": "success", "is_error": false, "result": "  "}""";

        assertThatThrownBy(() -> clientAnswering(ok(empty)).chatJson(PROMPT))
                .isInstanceOf(LlmException.class).hasMessageContaining("empty answer");
    }

    @Test
    void reportsUnreadableOutput() {
        assertThatThrownBy(() -> clientAnswering(new CommandRunner.Result(1, "boom", "crash", false))
                .chatJson(PROMPT)).isInstanceOf(LlmException.class).hasMessageContaining("no readable answer");
        assertThatThrownBy(() -> clientAnswering(ok("")).chatJson(PROMPT))
                .isInstanceOf(LlmException.class).hasMessageContaining("no readable answer");
    }

    @Test
    void tellsTheUserToSignIn() {
        assertThatThrownBy(() -> clientAnswering(failure(0, "Not logged in - Please run /login")).chatJson(PROMPT))
                .isInstanceOf(LlmException.class)
                .hasMessage("Claude is not signed in. Run `claude` once and sign in (/login).");
        assertThatThrownBy(() -> clientAnswering(failure(401, "authentication_error")).chatJson(PROMPT))
                .isInstanceOf(LlmException.class).hasMessageContaining("not signed in");
        assertThat(requests).hasSize(2);
    }

    @Test
    void tellsTheUserToSignInWhenOnlyStderrSaysSo() {
        assertThatThrownBy(() -> clientAnswering(new CommandRunner.Result(1, "", "Please run /login", false))
                .chatJson(PROMPT)).isInstanceOf(LlmException.class).hasMessageContaining("not signed in");
    }

    @Test
    void retriesRateLimitsWithGrowingWaits() {
        LlmClient client = clientAnswering(failure(429, "rate"), failure(529, "overloaded"), ok(OK));

        assertThat(client.chatJson(PROMPT)).contains("structured");

        assertThat(requests).hasSize(3);
        assertThat(sleeps).containsExactly(Duration.ofSeconds(2), Duration.ofSeconds(4));
    }

    @Test
    void givesUpAfterThreeAttempts() {
        LlmClient client = clientAnswering(failure(429, "a"), failure(429, "b"), failure(429, "c"));

        assertThatThrownBy(() -> client.chatJson(PROMPT)).isInstanceOf(LlmException.class)
                .hasMessage("Claude is rate limiting requests. Please try again shortly.");
        assertThat(requests).hasSize(3);
    }

    @Test
    void reportsServerErrors() {
        LlmClient client = clientAnswering(failure(500, "x"), failure(502, "x"), failure(503, "x"));

        assertThatThrownBy(() -> client.chatJson(PROMPT)).isInstanceOf(LlmException.class)
                .hasMessage("Claude is temporarily unavailable.");
    }

    @Test
    void doesNotRetryOtherErrors() {
        assertThatThrownBy(() -> clientAnswering(failure(400, "bad")).chatJson(PROMPT))
                .isInstanceOf(LlmException.class).hasMessageContaining("could not answer");
        assertThat(requests).hasSize(1);
        assertThat(sleeps).isEmpty();
    }

    @Test
    void reportsAMissingCommand() {
        assertThatThrownBy(() -> clientAnswering(new CommandRunner.StartFailedException("x", null)).chatJson(PROMPT))
                .isInstanceOf(LlmException.class)
                .hasMessage("The claude command was not found. Install Claude Code or set llm.command.");
    }

    @Test
    void anIoProblemOtherThanStartingIsNotReportedAsAMissingCommand() {
        assertThatThrownBy(() -> clientAnswering(new IOException("disk full")).chatJson(PROMPT))
                .isInstanceOf(LlmException.class).hasMessage("Could not run Claude: IOException");
        assertThatThrownBy(() -> clientAnswering(new IOException("disk full")).checkAvailable())
                .isInstanceOf(LlmException.class).hasMessage("Could not run Claude: IOException");
    }

    @Test
    void retriesATimeoutOnceAndSucceeds() {
        CommandRunner.Result timeout = new CommandRunner.Result(-1, "", "", true);

        assertThat(clientAnswering(timeout, ok(OK)).chatJson(PROMPT)).isNotBlank();
        assertThat(requests).hasSize(2);
    }

    @Test
    void failsWithTheLimitInTheMessageAfterTwoTimeouts() {
        CommandRunner.Result timeout = new CommandRunner.Result(-1, "", "", true);
        outputs.addAll(List.of(timeout, timeout, ok(OK)));
        LlmClient client = new LlmClient("claude", "m", Duration.ofMinutes(5), Duration.ofMinutes(1),
                Duration.ofMinutes(25), request -> {
                    requests.add(request);
                    return (CommandRunner.Result) outputs.remove(0);
                }, sleeps::add);

        assertThatThrownBy(() -> client.chatJson(PROMPT)).isInstanceOf(LlmException.class)
                .hasMessage("Claude took too long to answer (more than 5 minutes, tried twice). Please try again.");
        assertThat(requests).hasSize(2);
    }

    @Test
    void doesNotRetryACancelledCall() {
        assertThatThrownBy(() -> clientAnswering(new InterruptedException("cancelled"), ok(OK)).chatJson(PROMPT))
                .isInstanceOf(LlmException.class).hasMessage("The request to the model was interrupted.");
        assertThat(requests).hasSize(1);
    }

    @Test
    void timeoutGrowsWithTheTokenLimitAndIsCapped() {
        LlmClient client = new LlmClient("claude", "m", Duration.ofMinutes(5), Duration.ofMinutes(1),
                Duration.ofMinutes(25), request -> ok(OK), sleeps::add);

        assertThat(client.timeoutFor(new LlmClient.Prompt("s", "u", "t", SCHEMA, 1500)))
                .isEqualTo(Duration.ofSeconds(5 * 60 + 90));
        assertThat(client.timeoutFor(new LlmClient.Prompt("s", "u", "t", SCHEMA, 16000))).isEqualTo(Duration.ofMinutes(21));
        assertThat(client.timeoutFor(new LlmClient.Prompt("s", "u", "t", SCHEMA, 32000))).isEqualTo(Duration.ofMinutes(25));
    }

    @Test
    void theScaledTimeoutIsUsedForTheRequest() {
        LlmClient client = new LlmClient("claude", "m", Duration.ofMinutes(5), Duration.ofMinutes(1),
                Duration.ofMinutes(25), request -> {
                    requests.add(request);
                    return ok(OK);
                }, sleeps::add);
        client.chatJson(new LlmClient.Prompt("s", "u", "t", SCHEMA, 10000));

        assertThat(requests.get(0).timeout()).isEqualTo(Duration.ofMinutes(15));
    }

    @Test
    void aUsageLimitIsNotRetried() {
        assertThatThrownBy(() -> clientAnswering(failure(429, "You've hit your usage limit. Resets at 5pm."))
                .chatJson(PROMPT)).isInstanceOf(LlmException.class)
                .hasMessage("Your Claude usage limit has been reached. Try again after it resets.");
        assertThat(requests).hasSize(1);
        assertThat(sleeps).isEmpty();
    }

    @Test
    void aUsageLimitOnStderrIsRecognised() {
        assertThatThrownBy(() -> clientAnswering(new CommandRunner.Result(1, "", "Claude AI usage limit reached", false))
                .chatJson(PROMPT)).isInstanceOf(LlmException.class).hasMessageContaining("usage limit");
    }

    @Test
    void anUnrelated401InTheOutputIsNotASignInProblem() {
        assertThatThrownBy(() -> clientAnswering(new CommandRunner.Result(1, "", "crash at port 4010 line 401", false))
                .chatJson(PROMPT)).isInstanceOf(LlmException.class)
                .hasMessageContaining("no readable answer");
    }

    @Test
    void hidesOtherProvidersSwitchesFromTheCli() {
        clientAnswering(ok(OK)).chatJson(PROMPT);

        // Only meaningful for variables that exist; the filter itself is what matters, so check it on the names.
        java.util.Set<String> hidden = requests.get(0).unsetEnv();
        assertThat(hidden).allSatisfy(name -> assertThat(name.toUpperCase()).matches(
                "ANTHROPIC_.*(_KEY|_TOKEN)|CLAUDE_CODE_USE_BEDROCK|CLAUDE_CODE_USE_VERTEX|AWS_BEARER_TOKEN_BEDROCK"));
    }

    @Test
    void makesTheWorkFolderAgainWhenItWasDeleted() throws IOException {
        LlmClient client = clientAnswering(ok(OK), ok(OK));
        client.chatJson(PROMPT);
        java.nio.file.Path dir = requests.get(0).workDir();
        java.nio.file.Files.delete(dir);

        client.chatJson(PROMPT);

        assertThat(requests.get(1).workDir()).isDirectory();
    }

    /** Prints its first argument exactly as the program received it. */
    public static class ArgPrinter {
        public static void main(String[] args) {
            System.out.print(args[0]);
        }
    }

    @Test
    void windowsEscapedSchemaReachesAChildProcessUnchanged() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(java.io.File.separatorChar == '\\');
        String schema = "{\"a\":\"x \\\"quoted\\\" y\\\\\",\"path\":\"C:\\\\dir\\\\\",\"s\":\"two  spaces\"}";
        CommandRunner.Request request = new CommandRunner.Request(List.of(javaBinary(), "-cp",
                System.getProperty("java.class.path"), ArgPrinter.class.getName(),
                LlmClient.escapeQuotesForWindows(schema)), Map.of(), java.util.Set.of(),
                java.nio.file.Path.of("").toAbsolutePath(), "", Duration.ofSeconds(30));

        CommandRunner.Result result = new ProcessCommandRunner().run(request);

        assertThat(result.stdout()).isEqualTo(schema);
    }

    @Test
    void reportsACutOffAnswer() {
        String cut = """
                {"subtype": "success", "is_error": false, "stop_reason": "max_tokens", "result": "{\\"ans"}""";

        assertThatThrownBy(() -> clientAnswering(ok(cut)).chatJson(PROMPT))
                .isInstanceOf(LlmCutOffException.class).hasMessageContaining("cut off");
    }

    @Test
    void reportsACutOffAnswerFromTheCliError() {
        assertThatThrownBy(() -> clientAnswering(failure(0,
                "API Error: Claude's response exceeded the 30 output token maximum.")).chatJson(PROMPT))
                .isInstanceOf(LlmCutOffException.class).hasMessageContaining("cut off");
        assertThat(requests).hasSize(1);
    }

    @Test
    void reportsARefusal() {
        String refusal = """
                {"subtype": "success", "is_error": false, "stop_reason": "refusal", "result": ""}""";

        assertThatThrownBy(() -> clientAnswering(ok(refusal)).chatJson(PROMPT))
                .isInstanceOf(LlmException.class).hasMessage("Claude declined this request.");
    }

    @Test
    void keepsTheInterruptFlagWhenTheProcessIsKilled() {
        LlmClient client = clientAnswering(new InterruptedException());

        assertThatThrownBy(() -> client.chatJson(PROMPT)).isInstanceOf(LlmException.class)
                .hasMessageContaining("interrupted");
        assertThat(Thread.currentThread().isInterrupted()).isTrue();
    }

    @Test
    void runsOneRequestAtATimeInOrder() throws Exception {
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<String> order = new CopyOnWriteArrayList<>();
        AtomicReference<Integer> running = new AtomicReference<>(0);
        AtomicReference<Integer> maxRunning = new AtomicReference<>(0);
        LlmClient client = new LlmClient("claude", "m", Duration.ofSeconds(5), request -> {
            int now = running.updateAndGet(n -> n + 1);
            maxRunning.updateAndGet(m -> Math.max(m, now));
            order.add(request.stdin());
            firstStarted.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } finally {
                running.updateAndGet(n -> n - 1);
            }
            return ok(OK);
        }, sleeps::add);

        Future<String> first = executor.submit(() -> client.chatJson(prompt("one")));
        firstStarted.await(5, TimeUnit.SECONDS);
        Future<String> second = executor.submit(() -> client.chatJson(prompt("two")));
        Thread.sleep(200);
        release.countDown();

        first.get(5, TimeUnit.SECONDS);
        second.get(5, TimeUnit.SECONDS);
        assertThat(order).containsExactly("one", "two");
        assertThat(maxRunning.get()).isEqualTo(1);
    }

    /** A client with {@code slots} slots whose calls block until released; counts how many run at once. */
    private LlmClient blockingClient(int slots, CountDownLatch release, AtomicInteger running, AtomicInteger maxRunning) {
        return new LlmClient("claude", "m", Duration.ofSeconds(5), Duration.ZERO, Duration.ofSeconds(5), request -> {
            maxRunning.accumulateAndGet(running.incrementAndGet(), Math::max);
            try {
                release.await(5, TimeUnit.SECONDS);
            } finally {
                running.decrementAndGet();
            }
            return ok(OK);
        }, sleeps::add, slots);
    }

    @Test
    void allowsAsManyRequestsAtOnceAsConfigured() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger running = new AtomicInteger();
        AtomicInteger maxRunning = new AtomicInteger();
        LlmClient client = blockingClient(3, release, running, maxRunning);

        List<Future<String>> calls = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            calls.add(executor.submit(() -> client.chatJson(PROMPT)));
        }
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (running.get() < 3 && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        Thread.sleep(200);
        // The fourth call waits for a slot.
        assertThat(running.get()).isEqualTo(3);
        release.countDown();

        for (Future<String> call : calls) {
            call.get(5, TimeUnit.SECONDS);
        }
        assertThat(maxRunning.get()).isEqualTo(3);
    }

    @Test
    void aCountBelowOneMeansOne() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger running = new AtomicInteger();
        AtomicInteger maxRunning = new AtomicInteger();
        LlmClient client = blockingClient(0, release, running, maxRunning);

        Future<String> first = executor.submit(() -> client.chatJson(PROMPT));
        Future<String> second = executor.submit(() -> client.chatJson(PROMPT));
        Thread.sleep(200);
        release.countDown();

        first.get(5, TimeUnit.SECONDS);
        second.get(5, TimeUnit.SECONDS);
        assertThat(maxRunning.get()).isEqualTo(1);
    }

    @Test
    void aWaiterForASlotThatIsInterruptedFailsAndKeepsTheFlag() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger running = new AtomicInteger();
        LlmClient client = blockingClient(2, release, running, new AtomicInteger());
        executor.submit(() -> client.chatJson(PROMPT));
        executor.submit(() -> client.chatJson(PROMPT));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (running.get() < 2 && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        AtomicReference<Boolean> flag = new AtomicReference<>();
        Thread waiter = new Thread(() -> {
            try {
                client.chatJson(PROMPT);
            } catch (RuntimeException e) {
                thrown.set(e);
                flag.set(Thread.currentThread().isInterrupted());
            }
        });
        waiter.start();
        Thread.sleep(200);
        waiter.interrupt();
        waiter.join(5000);
        release.countDown();

        assertThat(thrown.get()).isInstanceOf(LlmException.class).hasMessage("Interrupted while waiting for Claude.");
        assertThat(flag.get()).isTrue();
    }

    private static LlmClient.Prompt prompt(String user) {
        return new LlmClient.Prompt("s", user, "test", SCHEMA, 100);
    }

    @Test
    void checksTheCliWithoutAPaidCallAndRemembersSuccess() {
        LlmClient client = clientAnswering(ok("2.1.352 (Claude Code)"));

        client.checkAvailable();
        client.checkAvailable();

        assertThat(requests).hasSize(1);
        assertThat(requests.get(0).command()).containsExactly("claude", "--version");
    }

    @Test
    void checkReportsAMissingCommand() {
        assertThatThrownBy(() -> clientAnswering(new CommandRunner.StartFailedException("nope", null)).checkAvailable())
                .isInstanceOf(LlmException.class).hasMessageContaining("was not found");
        assertThatThrownBy(() -> clientAnswering(new CommandRunner.Result(1, "", "", false)).checkAvailable())
                .isInstanceOf(LlmException.class).hasMessageContaining("did not start properly");
    }

    /** A main method that just sleeps, to stand in for a stuck claude process. */
    public static class Sleeper {
        public static void main(String[] args) throws Exception {
            System.in.readAllBytes();
            Thread.sleep(60_000);
        }
    }

    private static String javaBinary() {
        return System.getProperty("java.home") + java.io.File.separator + "bin" + java.io.File.separator + "java";
    }

    private static CommandRunner.Request sleepingProcess(Duration timeout) {
        return new CommandRunner.Request(List.of(javaBinary(), "-cp", System.getProperty("java.class.path"),
                Sleeper.class.getName()), Map.of(), java.util.Set.of(), java.nio.file.Path.of("").toAbsolutePath(),
                "", timeout);
    }

    @Test
    void realRunnerKillsAProcessThatRunsTooLong() throws Exception {
        CommandRunner.Result result = new ProcessCommandRunner().run(sleepingProcess(Duration.ofMillis(1500)));

        assertThat(result.timedOut()).isTrue();
    }

    @Test
    void realRunnerKillsTheProcessWhenInterrupted() throws Exception {
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        Thread thread = new Thread(() -> {
            try {
                new ProcessCommandRunner().run(sleepingProcess(Duration.ofSeconds(30)));
            } catch (Throwable e) {
                thrown.set(e);
            }
        });
        thread.start();
        Thread.sleep(1000);
        long start = System.nanoTime();
        thread.interrupt();
        thread.join(10_000);

        assertThat(thread.isAlive()).isFalse();
        assertThat(thrown.get()).isInstanceOf(InterruptedException.class);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(8));
    }

    @Test
    void realRunnerReportsAMissingCommand() {
        CommandRunner.Request request = new CommandRunner.Request(List.of("definitely-not-a-command-xyz"), Map.of(),
                java.util.Set.of(), java.nio.file.Path.of("").toAbsolutePath(), "", Duration.ofSeconds(5));

        assertThatThrownBy(() -> new ProcessCommandRunner().run(request)).isInstanceOf(CommandRunner.StartFailedException.class);
    }
}
