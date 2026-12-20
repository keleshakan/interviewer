package interviewer.inw.llm;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.stream.Collectors;

/**
 * Asks Claude through the Claude Code CLI installed on this machine, in headless mode ({@code claude -p}), using the user's own sign-in.
 * No key is needed. The prompt goes in through standard input and the answer comes back as one JSON object.
 * Up to {@code llm.max-concurrent} calls run at the same time; the others wait their turn.
 */
@Component
public class LlmClient {

    /**
     * One request to the model.
     *
     * @param schemaName  short identifier of the schema, used in logs
     * @param schema      JSON schema the answer must match, see {@link JsonSchemas}
     */
    public record Prompt(String system, String user, String schemaName, Map<String, Object> schema,
                         int maxTokens) {
    }

    /** Waits between two attempts; replaced in tests so they do not really wait. */
    interface Sleeper {
        void sleep(Duration duration) throws InterruptedException;
    }

    private static final Logger log = LoggerFactory.getLogger(LlmClient.class);

    private static final boolean WINDOWS = File.separatorChar == '\\';
    private static final String NOT_SIGNED_IN = "Claude is not signed in. Run `claude` once and sign in (/login).";
    private static final String CUT_OFF = "The model's answer was cut off. Please try again.";
    private static final String USAGE_LIMIT = "Your Claude usage limit has been reached. Try again after it resets.";
    private static final String RATE_LIMITED = "Claude is rate limiting requests. Please try again shortly.";
    private static final int STDERR_LOG_CHARS = 300;
    private static final int MAX_ATTEMPTS = 3;
    private static final Duration FIRST_RETRY_DELAY = Duration.ofSeconds(2);
    private static final Duration VERSION_CHECK_TIMEOUT = Duration.ofSeconds(20);

    /**
     * At most this many CLI processes run at a time and the others wait their turn in order (fair, first in first
     * out). The limit keeps the account under its rate limits and the machine's memory in check; a generation uses
     * several slots at once so its parts finish sooner, and grading shares the same queue.
     */
    private final Semaphore slots;

    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private final String command;
    private final String model;
    private final Duration baseTimeout;
    private final Duration perThousandTokens;
    private final Duration maxTimeout;
    private final CommandRunner runner;
    private final Sleeper sleeper;
    /** An empty directory, so the CLI finds no CLAUDE.md, project settings or agent files of this project. */
    private volatile Path workDir;
    private volatile boolean cliChecked;
    private final UsageMonitor usageMonitor;
    /** Ask the CLI for stream-json, which carries the rate limit events (llm.usage.stream = auto). */
    private final boolean streamRequested;
    /** Set when stream-json gave no result once; every later call then uses plain json. */
    private volatile boolean streamBroken;

    @Autowired
    public LlmClient(@Value("${llm.command:claude}") String command,
                     @Value("${llm.model}") String model,
                     @Value("${llm.read-timeout:PT5M}") Duration readTimeout,
                     @Value("${llm.read-timeout-per-1000-tokens:PT1M}") Duration perThousandTokens,
                     @Value("${llm.max-read-timeout:PT25M}") Duration maxReadTimeout,
                     @Value("${llm.max-concurrent:4}") int maxConcurrent,
                     @Value("${llm.usage.stream:auto}") String usageStream,
                     UsageMonitor usageMonitor) {
        this(command, model, readTimeout, perThousandTokens, maxReadTimeout, new ProcessCommandRunner(),
                duration -> Thread.sleep(duration), maxConcurrent, usageMonitor,
                !"off".equalsIgnoreCase(usageStream.strip()));
    }

    /** A fixed timeout for every call; used by tests that subclass the client. */
    public LlmClient(String command, String model, Duration readTimeout) {
        this(command, model, readTimeout, Duration.ZERO, readTimeout, new ProcessCommandRunner(),
                duration -> Thread.sleep(duration));
    }

    /** A fixed timeout for every call. */
    LlmClient(String command, String model, Duration readTimeout, CommandRunner runner, Sleeper sleeper) {
        this(command, model, readTimeout, Duration.ZERO, readTimeout, runner, sleeper);
    }

    LlmClient(String command, String model, Duration readTimeout, Duration perThousandTokens, Duration maxReadTimeout,
              CommandRunner runner, Sleeper sleeper) {
        this(command, model, readTimeout, perThousandTokens, maxReadTimeout, runner, sleeper, 1);
    }

    /** Plain json output and no usage monitor: what the tests that do not care about usage use. */
    LlmClient(String command, String model, Duration readTimeout, Duration perThousandTokens, Duration maxReadTimeout,
              CommandRunner runner, Sleeper sleeper, int maxConcurrent) {
        this(command, model, readTimeout, perThousandTokens, maxReadTimeout, runner, sleeper, maxConcurrent,
                UsageMonitor.disabled(), false);
    }

    LlmClient(String command, String model, Duration readTimeout, Duration perThousandTokens, Duration maxReadTimeout,
              CommandRunner runner, Sleeper sleeper, int maxConcurrent, UsageMonitor usageMonitor,
              boolean streamRequested) {
        this.usageMonitor = usageMonitor;
        this.streamRequested = streamRequested;
        this.slots = new Semaphore(Math.max(1, maxConcurrent), true);
        this.command = command;
        this.model = model;
        this.baseTimeout = readTimeout;
        this.perThousandTokens = perThousandTokens;
        // The cap never lowers the base: a misconfigured cap must not make every call fail early.
        this.maxTimeout = maxReadTimeout.compareTo(readTimeout) < 0 ? readTimeout : maxReadTimeout;
        this.runner = runner;
        this.sleeper = sleeper;
    }

    /**
     * Fails fast when the claude command is missing. It only runs {@code claude --version}: a check request would
     * cost quota, and the first real request reports a missing sign-in anyway.
     */
    public void checkAvailable() {
        if (cliChecked) {
            return;
        }
        CommandRunner.Result result;
        try {
            result = runner.run(new CommandRunner.Request(List.of(resolvedCommand(), "--version"), Map.of(), Set.of(),
                    workDir(), "", VERSION_CHECK_TIMEOUT));
        } catch (CommandRunner.StartFailedException e) {
            throw notFound();
        } catch (IOException e) {
            throw couldNotRun(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LlmException("Interrupted while checking the claude command.");
        }
        if (result.timedOut() || result.exitCode() != 0) {
            throw new LlmException("The claude command did not start properly. Check that Claude Code is installed.");
        }
        cliChecked = true;
    }

    /**
     * How long one call may run: a base plus an allowance per 1000 output tokens it may write (a long answer takes
     * longer to produce), at most the configured cap.
     */
    Duration timeoutFor(Prompt prompt) {
        Duration scaled = baseTimeout.plus(perThousandTokens.multipliedBy(Math.max(0, prompt.maxTokens())).dividedBy(1000));
        return scaled.compareTo(maxTimeout) > 0 ? maxTimeout : scaled;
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

    /** The most output tokens a retry after a cut-off answer may ask for. */
    public static final int MAX_RETRY_TOKENS = 32000;

    /**
     * Like {@link #chat}, but when the answer was cut off at the token limit the same request is sent once more with
     * a limit twice as large (at most {@link #MAX_RETRY_TOKENS}). Only a cut-off is retried; every other failure,
     * including an interrupt from a cancelled job, passes through at once.
     */
    public <T> T chatRetryingCutOff(Prompt prompt, Class<T> type) {
        try {
            return chat(prompt, type);
        } catch (LlmCutOffException e) {
            int larger = Math.min(MAX_RETRY_TOKENS, prompt.maxTokens() * 2);
            if (Thread.currentThread().isInterrupted() || larger <= prompt.maxTokens()) {
                throw e;
            }
            log.warn("The answer to '{}' was cut off at {} tokens; trying once more with {}", prompt.schemaName(),
                    prompt.maxTokens(), larger);
            return chat(new Prompt(prompt.system(), prompt.user(), prompt.schemaName(), prompt.schema(), larger),
                    type);
        }
    }

    /** Sends the prompt and returns the raw JSON text the model produced. */
    public String chatJson(Prompt prompt) {
        try {
            slots.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LlmException("Interrupted while waiting for Claude.");
        }
        Path systemFile = null;
        try {
            // Always a file: a Windows command line is limited to about 32,000 characters.
            systemFile = Files.createTempFile(workDir(), "system-", ".txt");
            Files.writeString(systemFile, prompt.system(), StandardCharsets.UTF_8);
            return answer(prompt, execute(prompt, systemFile));
        } catch (IOException e) {
            throw couldNotRun(e);
        } finally {
            if (systemFile != null) {
                try {
                    Files.deleteIfExists(systemFile);
                } catch (IOException ignored) {
                    // A leftover file in the temporary directory is harmless.
                }
            }
            slots.release();
        }
    }

    private CommandRunner.Request requestFor(Prompt prompt, Path systemFile, boolean stream) {
        return new CommandRunner.Request(arguments(prompt, systemFile, stream), environment(prompt),
                inheritedCredentials(), workDir(), prompt.user(), timeoutFor(prompt));
    }

    private List<String> arguments(Prompt prompt, Path systemFile, boolean stream) {
        // stream-json carries the rate_limit_event messages and needs --verbose with -p; its last "result" line is
        // the same object that json gives.
        List<String> format = stream ? List.of("--output-format", "stream-json", "--verbose")
                : List.of("--output-format", "json");
        List<String> args = new ArrayList<>(List.of(resolvedCommand(), "-p"));
        args.addAll(format);
        args.addAll(List.of("--no-session-persistence",
                // No tools, settings, plugins, MCP servers or slash commands, and nobody to answer permission
                // prompts: the model only answers.
                "--tools", "", "--restricted", "--safe-mode", "--setting-sources", "", "--strict-mcp-config",
                "--disable-slash-commands", "--permission-prompts", "none",
                "--model", model, "--system-prompt-file", systemFile.toString()));
        if (prompt.schema() != null) {
            // The CLI only accepts the schema inline, not as a file.
            String schema = jsonMapper.writeValueAsString(JsonSchemas.sanitizeForClaude(prompt.schema()));
            args.addAll(List.of("--json-schema", WINDOWS ? escapeQuotesForWindows(schema) : schema));
        }
        return args;
    }

    private static Map<String, String> environment(Prompt prompt) {
        Map<String, String> env = new HashMap<>();
        if (prompt.maxTokens() > 0) {
            env.put("CLAUDE_CODE_MAX_OUTPUT_TOKENS", String.valueOf(prompt.maxTokens()));
        }
        // No extended thinking: it only adds waiting time for these structured answers.
        env.put("MAX_THINKING_TOKENS", "0");
        return env;
    }

    /**
     * Keys and tokens from the environment are hidden from the CLI. With one set, it would use that credential and
     * bill it instead of using the user's sign-in.
     */
    private static Set<String> inheritedCredentials() {
        return System.getenv().keySet().stream()
                .filter(name -> {
                    String upper = name.toUpperCase(Locale.ROOT);
                    // Bedrock and Vertex switches would send the request to another provider than the subscription.
                    return (upper.startsWith("ANTHROPIC_") && (upper.endsWith("_KEY") || upper.endsWith("_TOKEN")))
                            || upper.equals("CLAUDE_CODE_USE_BEDROCK") || upper.equals("CLAUDE_CODE_USE_VERTEX")
                            || upper.equals("AWS_BEARER_TOKEN_BEDROCK");
                })
                .collect(Collectors.toSet());
    }

    /**
     * Java does not escape double quotes inside a Windows argument that has no space, so the program would receive
     * JSON without its quotes. This applies the usual C runtime rule: a quote becomes \\" and backslashes in front
     * of it are doubled.
     */
    static String escapeQuotesForWindows(String text) {
        StringBuilder out = new StringBuilder();
        int backslashes = 0;
        for (char c : text.toCharArray()) {
            if (c == '\\') {
                backslashes++;
                continue;
            }
            if (c == '"') {
                out.append("\\".repeat(backslashes * 2 + 1)).append('"');
            } else {
                out.append("\\".repeat(backslashes)).append(c);
            }
            backslashes = 0;
        }
        return out.append("\\".repeat(backslashes)).toString();
    }

    private String resolvedCommand() {
        return resolve(command, System.getenv("PATH"), Path.of(System.getProperty("user.home")));
    }

    /**
     * The PATH of a service or IDE window is sometimes out of date. When the command is not on it, the standard
     * install folder ~/.local/bin is tried.
     */
    static String resolve(String command, String searchPath, Path home) {
        if (command.contains("/") || command.contains("\\")) {
            return command;
        }
        String file = File.separatorChar == '\\' ? command + ".exe" : command;
        if (searchPath != null) {
            for (String entry : searchPath.split(File.pathSeparator)) {
                if (!entry.isBlank() && new File(entry, file).isFile()) {
                    return command;
                }
            }
        }
        Path installed = home.resolve(".local").resolve("bin").resolve(file);
        return Files.isRegularFile(installed) ? installed.toString() : command;
    }

    /** What one CLI run produced: either the answer object or a failure. */
    private record Outcome(JsonNode json, LlmException failure, int apiStatus, boolean retryable) {
    }

    /**
     * Runs the CLI and retries temporary API problems up to {@link #MAX_ATTEMPTS} times. A timeout is retried once:
     * a slow answer is often a one-off, and failing a long generation for it wastes all the work before it. An
     * interrupt (cancelled job) is never retried.
     */
    private Outcome execute(Prompt prompt, Path systemFile) {
        boolean stream = streamRequested && !streamBroken;
        CommandRunner.Request request = requestFor(prompt, systemFile, stream);
        boolean timedOutBefore = false;
        for (int attempt = 1; ; attempt++) {
            CommandRunner.Result result;
            long started = System.nanoTime();
            try {
                result = runner.run(request);
            } catch (CommandRunner.StartFailedException e) {
                throw notFound();
            } catch (IOException e) {
                throw couldNotRun(e);
            } catch (InterruptedException e) {
                // A cancelled generation: the process is already killed; keep the flag so the caller can tell.
                Thread.currentThread().interrupt();
                throw new LlmException("The request to the model was interrupted.");
            }
            if (result.timedOut()) {
                long minutes = request.timeout().toMinutes();
                log.warn("The call '{}' (max {} tokens) hit its {} min time limit after {} s", prompt.schemaName(),
                        prompt.maxTokens(), minutes, Duration.ofNanos(System.nanoTime() - started).toSeconds());
                if (timedOutBefore || Thread.currentThread().isInterrupted()) {
                    throw new LlmException("Claude took too long to answer (more than " + minutes
                            + " minutes, tried twice). Please try again.");
                }
                timedOutBefore = true;
                attempt--; // a timeout does not use up the attempts meant for API problems
                continue;
            }
            JsonNode json;
            if (stream) {
                StreamResult parsed = parseStream(result.stdout());
                parsed.rateLimitInfos().forEach(usageMonitor::observeRateLimit);
                if (parsed.result() == null && result.exitCode() == 0) {
                    // Output without a result object means this CLI cannot stream: stay on json from now on. Empty
                    // output proves nothing about streaming (a one-off), so only this request is repeated.
                    if (result.stdout().isBlank()) {
                        log.warn("The claude command gave no output in stream-json mode; repeating this request in json mode");
                    } else {
                        log.warn("The claude command gave no result in stream-json mode; using json mode from now on");
                        streamBroken = true;
                    }
                    stream = false;
                    request = requestFor(prompt, systemFile, false);
                    attempt--;
                    continue;
                }
                json = parsed.result();
            } else {
                json = readObject(result.stdout());
            }
            if (json != null && json.path("total_cost_usd").isNumber()) {
                usageMonitor.recordCost(json.path("total_cost_usd").asDouble());
            }
            Outcome outcome = parse(result, json, stream);
            if (!outcome.retryable() || attempt == MAX_ATTEMPTS) {
                return outcome;
            }
            Duration delay = FIRST_RETRY_DELAY.multipliedBy(1L << (attempt - 1));
            log.warn("Claude reported a temporary problem (HTTP {}); trying again in {} s", outcome.apiStatus(),
                    delay.toSeconds());
            try {
                sleeper.sleep(delay);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new LlmException("The request to the model was interrupted.");
            }
        }
    }

    /** The whole text as one JSON object, or null when it is not one. */
    private JsonNode readObject(String text) {
        if (text.isBlank()) {
            return null;
        }
        try {
            JsonNode json = jsonMapper.readTree(text);
            return json != null && json.isObject() ? json : null;
        } catch (JacksonException e) {
            return null;
        }
    }

    /** What stream-json output held: the final result object and every rate limit report. */
    record StreamResult(JsonNode result, List<JsonNode> rateLimitInfos) {
    }

    /**
     * Reads stream-json output: one JSON object per line. The last line of type "result" is the answer object (the
     * same one json mode prints); {@code rate_limit_event} lines carry the usage figures. Output that is a single
     * object without a type, or of type "result" (json mode, and the older tests), is accepted as the result too.
     * Lines that are not JSON objects are skipped, and their text is never logged.
     */
    StreamResult parseStream(String stdout) {
        JsonNode result = null;
        List<JsonNode> infos = new ArrayList<>();
        for (String line : stdout.split("\\R")) {
            JsonNode json = line.isBlank() ? null : readObject(line);
            if (json == null) {
                continue;
            }
            String type = json.path("type").asString("");
            if (type.equals("result")) {
                result = json;
            } else if (type.equals("rate_limit_event") && json.path("rate_limit_info").isObject()) {
                infos.add(json.path("rate_limit_info"));
            }
        }
        if (result == null) {
            JsonNode whole = readObject(stdout);
            if (whole != null && (whole.path("type").isMissingNode() || whole.path("type").asString("").equals("result"))) {
                result = whole;
            }
        }
        return new StreamResult(result, infos);
    }

    private Outcome parse(CommandRunner.Result result, JsonNode json, boolean streamMode) {
        if (json == null || !json.isObject()) {
            // No JSON at all: the CLI itself failed. Its output is not logged, it could hold private details.
            // Only the start of stderr is logged: the CLI's own messages, never the prompt.
            String stderr = result.stderr().strip().replaceAll("\\s+", " ");
            log.warn("The claude command ended with exit code {} and no readable answer; stderr: {}",
                    result.exitCode(), stderr.length() > STDERR_LOG_CHARS ? stderr.substring(0, STDERR_LOG_CHARS) : stderr);
            // Stream stdout is a log of events that can quote anything (even the word "resets"), so only stderr counts.
            String hint = (streamMode ? result.stderr() : result.stderr() + " " + result.stdout())
                    .toLowerCase(Locale.ROOT);
            if (isNotSignedIn(hint)) {
                return failed(NOT_SIGNED_IN, 401, false);
            }
            if (isUsageLimit(hint)) {
                return failed(USAGE_LIMIT, 0, false);
            }
            return failed("Claude returned no readable answer. Please try again.", 0, false);
        }
        int status = json.path("api_error_status").asInt(0);
        String text = json.path("result").asString("");
        boolean error = json.path("is_error").asBoolean(false);
        String subtype = json.path("subtype").asString("");
        if (!error && "success".equals(subtype)) {
            return new Outcome(json, null, status, false);
        }
        log.warn("Claude reported an error (subtype: {}, HTTP status: {}, terminal reason: {})", subtype, status,
                json.path("terminal_reason").asString("?"));
        String lower = text.toLowerCase(Locale.ROOT);
        if (status == 401 || status == 403 || isNotSignedIn(lower)) {
            return failed(NOT_SIGNED_IN, status, false);
        }
        // A subscription limit also arrives as 429, but waiting a few seconds will not help.
        if (isUsageLimit(lower)) {
            return failed(USAGE_LIMIT, status, false);
        }
        if (status == 429) {
            return failed(RATE_LIMITED, status, true);
        }
        if (status >= 500) {
            return failed("Claude is temporarily unavailable.", status, true);
        }
        if (lower.contains("output token maximum")) {
            return failed(CUT_OFF, status, false);
        }
        return failed("Claude could not answer this request. Please try again.", status, false);
    }

    /** Clear phrases only; a bare "401" can appear in unrelated text. */
    private static boolean isNotSignedIn(String lower) {
        return lower.contains("/login") || lower.contains("not logged in") || lower.contains("invalid api key")
                || lower.contains("authentication_error") || lower.contains("failed to authenticate");
    }

    private static boolean isUsageLimit(String lower) {
        return lower.contains("usage limit") || lower.contains("limit reached") || lower.contains("resets");
    }

    private static Outcome failed(String message, int status, boolean retryable) {
        LlmException failure;
        if (message.equals(CUT_OFF)) {
            failure = new LlmCutOffException(message);
        } else if (message.equals(USAGE_LIMIT)) {
            failure = new LlmUsageLimitException(message);
        } else if (message.equals(NOT_SIGNED_IN)) {
            failure = new LlmNotSignedInException(message);
        } else if (message.equals(RATE_LIMITED)) {
            failure = new LlmRateLimitedException(message);
        } else {
            failure = new LlmException(message);
        }
        return new Outcome(null, failure, status, retryable);
    }

    private String answer(Prompt prompt, Outcome outcome) {
        if (outcome.failure() != null) {
            throw outcome.failure();
        }
        JsonNode json = outcome.json();
        String stopReason = json.path("stop_reason").asString("");
        JsonNode usage = json.path("usage");
        log.info("Claude answered '{}' using {} input and {} output tokens in {} ms (stop reason: {})",
                prompt.schemaName(), usage.path("input_tokens").asString("?"),
                usage.path("output_tokens").asString("?"), json.path("duration_ms").asString("?"), stopReason);
        if ("max_tokens".equals(stopReason)) {
            throw new LlmCutOffException(CUT_OFF);
        }
        if ("refusal".equals(stopReason)) {
            throw new LlmException("Claude declined this request.");
        }
        JsonNode structured = json.path("structured_output");
        String content = structured.isObject() || structured.isArray()
                ? jsonMapper.writeValueAsString(structured)
                : json.path("result").asString("");
        if (content.isBlank()) {
            throw new LlmException("The model returned an empty answer. Please try again.");
        }
        return content;
    }

    private static LlmException couldNotRun(IOException e) {
        return new LlmException("Could not run Claude: " + e.getClass().getSimpleName());
    }

    private static LlmException notFound() {
        return new LlmException("The claude command was not found. Install Claude Code or set llm.command.");
    }

    /** Created on first use; the folder is removed when the JVM exits. */
    private Path workDir() {
        Path dir = workDir;
        if (dir == null || !Files.isDirectory(dir)) {
            synchronized (this) {
                // Temp cleaners may delete the folder while the app runs; make it again.
                if (workDir == null || !Files.isDirectory(workDir)) {
                    try {
                        Path created = Files.createTempDirectory("interviewer-claude-");
                        created.toFile().deleteOnExit();
                        workDir = created;
                    } catch (IOException e) {
                        throw new LlmException("Could not create a temporary folder for Claude.");
                    }
                }
                dir = workDir;
            }
        }
        return dir;
    }
}
