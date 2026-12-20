package interviewer.inw.llm;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * Knows how much of the Claude subscription is used, so a long-running job can stop before the limit.
 *
 * <p>Two sources, best first. {@code CLI}: the Claude Code CLI reports the account's real utilization per window
 * (the 5-hour session, the week) in {@code rate_limit_event} messages; {@link LlmClient} passes them to
 * {@link #observeRateLimit}. {@code ESTIMATE}: when the CLI reports nothing, this app's own cost over the last 5
 * hours divided by a budget the user configures; it is a guess and cannot see other Claude Code use on the account.
 * {@code NONE}: neither is available.
 *
 * <p>Only numbers are kept: nothing about credentials, prompts or answers.
 */
@Component
public class UsageMonitor {

    public enum Source { CLI, ESTIMATE, NONE }

    /** {@link Snapshot#highest} when there is no gauge. */
    public static final double NO_VALUE = -1;

    /**
     * One window of the account's allowance.
     *
     * @param name        "five_hour", "seven_day", ... or "estimate"
     * @param utilization fraction of the window used; 1.0 is the limit and it can be above it
     * @param resetsAt    when the window starts over; null for the estimate
     * @param status      what the CLI said ("allowed", "allowed_warning", "rejected"), "allowed" when it said nothing
     */
    public record Window(String name, double utilization, Instant resetsAt, String status, Instant observedAt) {
    }

    /**
     * @param highest        the highest fraction over the watched windows (or the estimate); {@link #NO_VALUE} for NONE
     * @param blockingWindow the watched window that has the highest value; null when there is no CLI reading
     * @param windows        every current window, also those that are not watched
     * @param observedAt     when the latest reading was made; null for NONE
     */
    public record Snapshot(Source source, double highest, String blockingWindow, List<Window> windows,
                           Instant observedAt) {
    }

    private static final Logger log = LoggerFactory.getLogger(UsageMonitor.class);

    private static final Duration ESTIMATE_PERIOD = Duration.ofHours(5);
    /** A reading without a reset time must not block the gauge for ever, so it expires after this long. */
    private static final Duration UNKNOWN_RESET_LIFETIME = Duration.ofHours(1);
    /** A reset time this large is in milliseconds, not seconds (seconds stay below it until the year 5138). */
    private static final long MILLIS_THRESHOLD = 100_000_000_000L;
    private static final String ESTIMATE_WINDOW = "estimate";

    private record Cost(Instant at, double usd) {
    }

    private final Clock clock;
    private final double budgetUsd;
    private final Set<String> watched;
    private final Map<String, Window> windows = new LinkedHashMap<>();
    private final Deque<Cost> costs = new ArrayDeque<>();
    private boolean sawCli;
    private boolean loggedGauge;
    private boolean loggedEstimate;
    private final List<Consumer<Snapshot>> listeners = new CopyOnWriteArrayList<>();

    @Autowired
    public UsageMonitor(Clock clock,
                        @Value("${llm.usage.estimate-budget-usd-5h:0}") double budgetUsd,
                        @Value("${llm.usage.windows:five_hour,seven_day}") String watchedWindows) {
        this.clock = clock;
        this.budgetUsd = budgetUsd;
        this.watched = Arrays.stream(watchedWindows.split(",")).map(String::strip).filter(name -> !name.isEmpty())
                .collect(Collectors.toSet());
    }

    public UsageMonitor(Clock clock, double budgetUsd) {
        this(clock, budgetUsd, "five_hour,seven_day");
    }

    /** For tests that do not care about usage: no budget, so it only reports what the CLI says. */
    public static UsageMonitor disabled() {
        return new UsageMonitor(Clock.systemUTC(), 0);
    }

    /**
     * Reads a {@code rate_limit_info} object. The exact shape was taken from the CLI's own documentation, not from a
     * live run, so both forms are accepted: the window that limits right now (with {@code rateLimitType}) and one
     * entry per window (as keys or in a {@code windows} object or array). Anything unreadable is ignored.
     */
    public void observeRateLimit(JsonNode info) {
        boolean changed;
        synchronized (this) {
            changed = observe(info);
        }
        if (changed) {
            notifyListeners();
        }
    }

    /**
     * Calls {@code listener} with a fresh snapshot after every new reading. Used to cancel a running job at once when
     * the limit is reached. It runs on the thread that made the reading, so it must be quick.
     */
    public void addListener(Consumer<Snapshot> listener) {
        listeners.add(listener);
    }

    private void notifyListeners() {
        if (listeners.isEmpty()) {
            return;
        }
        Snapshot snapshot = snapshot();
        for (Consumer<Snapshot> listener : listeners) {
            try {
                listener.accept(snapshot);
            } catch (RuntimeException e) {
                log.warn("A usage listener failed: {}", e.getClass().getSimpleName());
            }
        }
    }

    private boolean observe(JsonNode info) {
        if (info == null || !info.isObject()) {
            return false;
        }
        List<Window> found = new ArrayList<>();
        if (info.path("rateLimitType").isString()) {
            read(info.path("rateLimitType").asString(), info).ifPresent(found::add);
        }
        for (Map.Entry<String, JsonNode> entry : info.properties()) {
            String key = snake(entry.getKey());
            JsonNode value = entry.getValue();
            if (isWindowName(key) && value.isObject()) {
                read(key, value).ifPresent(found::add);
            } else if ((key.equals("windows") || key.equals("unified_windows"))) {
                collect(value, found);
            }
        }
        if (found.isEmpty()) {
            log.debug("A rate limit message had no readable utilization");
            return false;
        }
        for (Window window : found) {
            windows.put(window.name(), window);
        }
        sawCli = true;
        if (!loggedGauge) {
            loggedGauge = true;
            Window first = found.get(0);
            log.info("Usage gauge: Claude Code reports utilization ({} {})", first.name(),
                    String.format(Locale.ROOT, "%.2f", first.utilization()));
        }
        return true;
    }

    private void collect(JsonNode container, List<Window> found) {
        if (container.isObject()) {
            for (Map.Entry<String, JsonNode> entry : container.properties()) {
                if (entry.getValue().isObject()) {
                    read(snake(entry.getKey()), entry.getValue()).ifPresent(found::add);
                }
            }
        } else if (container.isArray()) {
            for (JsonNode item : container) {
                for (String field : List.of("rateLimitType", "window", "name", "type")) {
                    if (item.path(field).isString()) {
                        read(snake(item.path(field).asString()), item).ifPresent(found::add);
                        break;
                    }
                }
            }
        }
    }

    private Optional<Window> read(String rawName, JsonNode node) {
        String name = snake(rawName);
        String status = node.path("status").isString() ? node.path("status").asString() : "allowed";
        Double utilization = null;
        if (node.path("utilization").isNumber()) {
            utilization = node.path("utilization").asDouble();
        } else if (node.path("surpassedThreshold").isNumber()) {
            // Only a lower bound: the CLI says it passed this threshold, not how far past it is.
            utilization = node.path("surpassedThreshold").asDouble();
        }
        if ("rejected".equals(status)) {
            utilization = Math.max(utilization == null ? 0 : utilization, 1.0);
        }
        if (utilization == null || utilization.isNaN() || utilization < 0) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        Instant resetsAt = null;
        if (node.path("resetsAt").isNumber()) {
            long value = node.path("resetsAt").asLong();
            resetsAt = value >= MILLIS_THRESHOLD ? Instant.ofEpochMilli(value) : Instant.ofEpochSecond(value);
        }
        return Optional.of(new Window(name, utilization, resetsAt, status, now));
    }

    /** "fiveHour" and "five_hour" are the same name. */
    private static String snake(String name) {
        return name.replaceAll("([a-z0-9])([A-Z])", "$1_$2").toLowerCase(Locale.ROOT);
    }

    private static boolean isWindowName(String name) {
        return name.equals("five_hour") || name.startsWith("seven_day");
    }

    /** Adds what one call cost, for the estimate. */
    public void recordCost(double totalCostUsd) {
        synchronized (this) {
            if (totalCostUsd <= 0 || Double.isNaN(totalCostUsd)) {
                return;
            }
            Instant now = clock.instant();
            costs.addLast(new Cost(now, totalCostUsd));
            dropOldCosts(now);
            if (!sawCli && budgetUsd > 0 && !loggedEstimate) {
                loggedEstimate = true;
                log.info("Usage gauge: Claude Code reported no utilization; using an estimate from this app's own cost");
            }
        }
        if (budgetUsd > 0) {
            notifyListeners(); // the estimate moved
        }
    }

    private void dropOldCosts(Instant now) {
        Instant limit = now.minus(ESTIMATE_PERIOD);
        while (!costs.isEmpty() && costs.peekFirst().at().isBefore(limit)) {
            costs.removeFirst();
        }
    }

    /** True once the CLI has reported any utilization. */
    public synchronized boolean sawCliObservation() {
        return sawCli;
    }

    /** The current gauge. A window whose reset time has passed is forgotten: its utilization is unknown again. */
    public synchronized Snapshot snapshot() {
        Instant now = clock.instant();
        windows.values().removeIf(window -> window.resetsAt() == null
                ? window.observedAt().plus(UNKNOWN_RESET_LIFETIME).isBefore(now)
                : window.resetsAt().isBefore(now));
        List<Window> current = List.copyOf(windows.values());
        Window highest = null;
        for (Window window : current) {
            if (watched.contains(window.name()) && (highest == null || window.utilization() > highest.utilization())) {
                highest = window;
            }
        }
        if (highest != null) {
            Instant latest = current.stream().map(Window::observedAt).max(Instant::compareTo).orElse(now);
            return new Snapshot(Source.CLI, highest.utilization(), highest.name(), current, latest);
        }
        if (budgetUsd > 0) {
            dropOldCosts(now);
            double spent = costs.stream().mapToDouble(Cost::usd).sum();
            double fraction = spent / budgetUsd;
            List<Window> estimate = List.of(new Window(ESTIMATE_WINDOW, fraction, null, "allowed", now));
            return new Snapshot(Source.ESTIMATE, fraction, null, estimate, now);
        }
        return new Snapshot(Source.NONE, NO_VALUE, null, current, null);
    }
}
