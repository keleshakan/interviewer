package interviewer.inw.bank;

import interviewer.inw.assessment.AssessmentGenerator;
import interviewer.inw.assessment.GeneratedBatch;
import interviewer.inw.assessment.GenerationCancelledException;
import interviewer.inw.assessment.GenerationJobs;
import interviewer.inw.assessment.GenerationStage;
import interviewer.inw.assessment.Seniority;
import interviewer.inw.grading.GradingService;
import interviewer.inw.llm.LlmClient;
import interviewer.inw.llm.LlmException;
import interviewer.inw.llm.LlmNotSignedInException;
import interviewer.inw.llm.LlmUsageLimitException;
import interviewer.inw.llm.UsageMonitor;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Fills the question bank in the background, one batch at a time, and saves every clean batch at once, so stopping
 * loses at most the batch in progress. It has its own thread, so a candidate's assessment never waits in its queue,
 * and it uses one {@code claude} process at a time.
 *
 * <p>It stops when: the user presses Stop (the running call is cancelled), the highest usage window reaches the
 * threshold (checked between batches), usage reaches the hard limit or Claude rejects requests (the running call is
 * cancelled at once), every selected level has reached its targets, or too many batches fail in a row. Candidate
 * generation and grading come first: between stages the job waits while either has work queued. A run lives in
 * memory only; after a restart nothing runs and nothing resumes by itself.
 *
 * <p>This class is deliberately not {@code @Transactional}: each {@link QuestionBank} save commits on its own.
 */
@Service
public class BankGenerationService {

    /** Waits between two checks and before a retry; replaced in tests so they do not really wait. */
    interface Sleeper {
        void sleep(Duration duration) throws InterruptedException;
    }

    record Settings(boolean enabled, double threshold, double hardStop, int maxFailures, int maxEmptyBatches,
                    Duration backoffInitial,
                    Duration backoffMax) {
    }

    /** How a run ended. */
    private record End(BankRunState state, BankStopReason reason, String message) {
    }

    /** The largest per-level target the page may ask for. */
    static final int MAX_TARGET = 10_000;
    private static final Duration CANDIDATE_POLL = Duration.ofSeconds(2);
    private static final String USAGE_LIMIT_MESSAGE =
            "Stopped: Claude reported that its usage limit has been reached. Try again after it resets.";

    private static final Logger log = LoggerFactory.getLogger(BankGenerationService.class);

    private final AssessmentGenerator generator;
    private final QuestionBank bank;
    private final UsageMonitor usage;
    private final GenerationJobs candidateJobs;
    private final GradingService grading;
    private final LlmClient llmClient;
    private final Clock clock;
    private final Settings settings;
    private final ExecutorService executor;
    private final Sleeper sleeper;
    private final Random random;
    private final BankPlanner planner = new BankPlanner();

    // Everything below is guarded by "this", except the two volatile fields the job thread reads without the lock.
    private BankRunState state = BankRunState.IDLE;
    private BankPhase phase;
    private BankStopReason stopReason;
    private String message;
    private BankRunOptions options;
    private Instant startedAt;
    private Instant finishedAt;
    private BankPlanner.Cell current;
    private int batches;
    private int failedBatches;
    private int mcSaved;
    private int codingSaved;
    private int mcRejected;
    private int codingRejected;
    private int duplicates;
    private int consecutiveFailures;
    private int emptyBatches;
    private String lastErrorMessage;
    private Instant lastErrorAt;
    /** The thread of the running job; null when nothing runs, so a late interrupt can never hit another task. */
    private Thread jobThread;
    private volatile boolean stopRequested;
    /** Set by the usage listener when the hard limit is reached; the job then reports USAGE_LIMIT. */
    private volatile UsageMonitor.Snapshot hardStop;

    @Autowired
    public BankGenerationService(AssessmentGenerator generator, QuestionBank bank, UsageMonitor usage,
                                 GenerationJobs candidateJobs, GradingService grading, LlmClient llmClient,
                                 Clock clock,
                                 @Value("${bank.generation.enabled:true}") boolean enabled,
                                 @Value("${bank.generation.usage-threshold:0.90}") double threshold,
                                 @Value("${bank.generation.hard-stop:0.95}") double hardStop,
                                 @Value("${bank.generation.max-consecutive-failures:5}") int maxFailures,
                                 @Value("${bank.generation.max-empty-batches:10}") int maxEmptyBatches,
                                 @Value("${bank.generation.backoff-initial:30s}") Duration backoffInitial,
                                 @Value("${bank.generation.backoff-max:5m}") Duration backoffMax) {
        this(generator, bank, usage, candidateJobs, grading, llmClient, clock,
                new Settings(enabled, threshold, hardStop, Math.max(1, maxFailures), Math.max(1, maxEmptyBatches),
                        backoffInitial, backoffMax),
                Executors.newSingleThreadExecutor(Thread.ofPlatform().name("bank-generation").daemon().factory()),
                duration -> Thread.sleep(duration), ThreadLocalRandom.current());
    }

    BankGenerationService(AssessmentGenerator generator, QuestionBank bank, UsageMonitor usage,
                          GenerationJobs candidateJobs, GradingService grading, LlmClient llmClient, Clock clock,
                          Settings settings, ExecutorService executor, Sleeper sleeper, Random random) {
        this.generator = generator;
        this.bank = bank;
        this.usage = usage;
        this.candidateJobs = candidateJobs;
        this.grading = grading;
        this.llmClient = llmClient;
        this.clock = clock;
        this.settings = settings;
        this.executor = executor;
        this.sleeper = sleeper;
        this.random = random;
        // Cancels the running call at once at the hard limit: a batch is minutes long, so waiting for the end of it
        // could run past the account's limit.
        usage.addListener(this::onUsage);
    }

    // ---- start, stop, status ------------------------------------------------------------------------------------

    /** @throws BankStartException when the run may not start (see its code) */
    public BankGenerationStatus start(BankRunOptions requested) {
        if (!settings.enabled()) {
            throw new BankStartException(403, "DISABLED",
                    "Question generation is switched off on this server (bank.generation.enabled).");
        }
        BankRunOptions run = validated(requested);
        synchronized (this) {
            requireNotRunning();
        }
        if (!generator.isReviewEnabled()) {
            throw new BankStartException(409, "REVIEW_DISABLED", "The question bank needs the review of the questions."
                    + " Set assessment.review.enabled to true, because questions that were not reviewed are not checked.");
        }
        llmClient.checkAvailable(); // LlmException -> 502
        UsageMonitor.Snapshot snapshot = usage.snapshot();
        if (snapshot.source() != UsageMonitor.Source.NONE && snapshot.highest() >= settings.threshold()) {
            throw new BankStartException(409, "USAGE_THRESHOLD", "Claude usage is at " + percent(snapshot.highest())
                    + "% of " + describeWindow(snapshot) + " (limit " + percent(settings.threshold())
                    + "%). Try again after it resets.", resetsAt(snapshot));
        }
        if (snapshot.source() == UsageMonitor.Source.NONE && !run.acknowledgeNoGauge()) {
            throw new BankStartException(409, "NO_GAUGE", "No Claude usage figure is available, so the generator cannot"
                    + " stop at " + percent(settings.threshold()) + "%. Confirm to run it anyway; it still stops when"
                    + " Claude reports the limit.");
        }
        synchronized (this) {
            requireNotRunning();
            resetRun(run);
            executor.execute(this::run);
            return buildStatus();
        }
    }

    /** Asks the running job to stop and cancels its current call. Harmless when nothing runs. */
    public synchronized BankGenerationStatus stop() {
        if (state == BankRunState.RUNNING) {
            state = BankRunState.STOPPING;
        }
        if (state == BankRunState.STOPPING) {
            stopRequested = true;
            if (jobThread != null) {
                jobThread.interrupt(); // ProcessCommandRunner kills the claude process and its children
            }
        }
        return buildStatus();
    }

    /** Never waits for the job thread. */
    public synchronized BankGenerationStatus status() {
        return buildStatus();
    }

    @PreDestroy
    void shutdown() {
        stopRequested = true;
        executor.shutdownNow();
    }

    private BankRunOptions validated(BankRunOptions requested) {
        if (requested == null || requested.levels() == null || requested.levels().isEmpty()) {
            throw new BankStartException(400, "NO_LEVEL", "Choose at least one level.");
        }
        for (Integer target : new Integer[] {requested.targetMcPerLevel(), requested.targetCodingPerLevel()}) {
            if (target != null && (target < 1 || target > MAX_TARGET)) {
                throw new BankStartException(400, "BAD_TARGET",
                        "A target must be a whole number from 1 to " + MAX_TARGET + ", or empty for no limit.");
            }
        }
        return new BankRunOptions(List.copyOf(new LinkedHashSet<>(requested.levels())), requested.targetMcPerLevel(),
                requested.targetCodingPerLevel(), requested.acknowledgeNoGauge());
    }

    private void requireNotRunning() {
        if (state == BankRunState.RUNNING || state == BankRunState.STOPPING) {
            throw new BankStartException(409, "ALREADY_RUNNING", "The generator is already running.");
        }
    }

    private void resetRun(BankRunOptions run) {
        state = BankRunState.RUNNING;
        phase = BankPhase.WRITING;
        stopReason = null;
        message = null;
        options = run;
        startedAt = clock.instant();
        finishedAt = null;
        current = null;
        batches = failedBatches = mcSaved = codingSaved = mcRejected = codingRejected = duplicates = 0;
        consecutiveFailures = 0;
        emptyBatches = 0;
        lastErrorMessage = null;
        lastErrorAt = null;
        stopRequested = false;
        hardStop = null;
    }

    // ---- the job -----------------------------------------------------------------------------------------------

    private void run() {
        BankRunOptions run;
        synchronized (this) {
            run = options;
            Thread.interrupted(); // a stale flag from an earlier task must not stop this one
            jobThread = Thread.currentThread();
        }
        End end;
        try {
            end = loop(run);
        } catch (Throwable e) {
            log.error("The question bank generator failed unexpectedly", e);
            end = new End(BankRunState.FAILED, BankStopReason.INTERNAL_ERROR,
                    "The generator stopped because of an unexpected error. See the server log.");
        }
        finish(end);
    }

    private End loop(BankRunOptions run) {
        while (true) {
            End stopped = stopEnd();
            if (stopped != null) {
                return stopped;
            }
            UsageMonitor.Snapshot snapshot = usage.snapshot();
            if (isHard(snapshot)) {
                return hardEnd(snapshot);
            }
            if (snapshot.source() != UsageMonitor.Source.NONE && snapshot.highest() >= settings.threshold()) {
                return new End(BankRunState.STOPPED, BankStopReason.USAGE_THRESHOLD, "Stopped: Claude usage reached "
                        + percent(snapshot.highest()) + "% of " + describeWindow(snapshot) + " (limit "
                        + percent(settings.threshold()) + "%).");
            }
            Optional<BankPlanner.Cell> next = planner.next(bank.counts(), run.levels(), run.targetMcPerLevel(),
                    run.targetCodingPerLevel(), random);
            if (next.isEmpty()) {
                return new End(BankRunState.COMPLETED, BankStopReason.TARGET_REACHED,
                        "Finished: every selected level has reached its target.");
            }
            BankPlanner.Cell cell = next.get();
            setCurrent(cell);
            String failure = null;
            int saved = 0;
            try {
                waitForCandidates();
                GeneratedBatch batch = generator.generateBatch(cell.level(), cell.kind(), this::onStage);
                stopped = stopEnd(); // an interrupted batch is thrown away, never saved half-checked
                if (stopped != null) {
                    return stopped;
                }
                if (batch.reviewFailed()) {
                    failure = "The review of the new questions did not complete, so none of them were kept.";
                } else {
                    saved = save(batch);
                }
            } catch (LlmUsageLimitException e) {
                return new End(BankRunState.STOPPED, BankStopReason.USAGE_LIMIT, USAGE_LIMIT_MESSAGE);
            } catch (LlmNotSignedInException e) {
                return new End(BankRunState.FAILED, BankStopReason.LLM_UNAVAILABLE, e.getMessage());
            } catch (RuntimeException e) {
                stopped = stopEnd();
                if (stopped != null) {
                    return stopped;
                }
                if (e instanceof GenerationCancelledException) {
                    return new End(BankRunState.STOPPED, BankStopReason.USER, "Stopped.");
                }
                log.warn("A bank batch for {} {} failed: {} {}", cell.level(), cell.kind(),
                        e.getClass().getSimpleName(), e instanceof LlmException ? e.getMessage() : "");
                failure = e instanceof LlmException ? e.getMessage()
                        : "The batch failed unexpectedly. See the server log.";
            }
            setCurrent(null);
            if (failure == null) {
                End empty = recordSuccess(saved);
                if (empty != null) {
                    return empty;
                }
                continue;
            }
            End tooMany = recordFailure(failure);
            if (tooMany != null) {
                return tooMany;
            }
            End interrupted = backOff();
            if (interrupted != null) {
                return interrupted;
            }
        }
    }

    /** @return how many questions were added to the bank */
    private int save(GeneratedBatch batch) {
        setPhase(BankPhase.SAVING);
        if (batch.kind() == GeneratedBatch.Kind.CODING) {
            SaveResult result = batch.coding().isEmpty() ? new SaveResult(0, 0) : bank.saveCoding(batch.level(),
                    batch.coding().stream().map(c -> new CodingItem(c.pattern(), c.question())).toList());
            addCounts(0, result.saved(), 0, Math.max(0, batch.written() - batch.coding().size()), result.duplicates());
            return result.saved();
        }
        List<McItem> items = new ArrayList<>();
        for (GeneratedBatch.CheckedQuestion q : batch.mc()) {
            List<String> options = new ArrayList<>();
            options.add(q.correctAnswer());
            options.addAll(q.wrongAnswers());
            items.add(new McItem(q.group(), q.kind(), q.asksWhatIsWrong(), q.topic(), q.scenario(), q.code(),
                    q.question(), options, q.explanation(), q.verifiedByRun()));
        }
        SaveResult result = items.isEmpty() ? new SaveResult(0, 0) : bank.saveMultipleChoice(batch.level(), items);
        addCounts(result.saved(), 0, Math.max(0, batch.written() - batch.mc().size()), 0, result.duplicates());
        return result.saved();
    }

    /** The stage callback: stops at a stage boundary when asked, and lets candidates go first. */
    private void onStage(GenerationStage stage) {
        if (stopEnd() != null) {
            throw new GenerationCancelledException();
        }
        BankPhase next = switch (stage) {
            case WRITING_QUESTIONS, WRITING_CODING, REWRITING -> BankPhase.WRITING;
            case CHECKING_QUESTIONS -> BankPhase.CHECKING;
            case REVIEWING -> BankPhase.REVIEWING;
            case TESTING_CODING -> BankPhase.TESTING;
        };
        setPhase(next);
        if (waitForCandidates()) {
            setPhase(next);
        }
    }

    /**
     * A candidate's generation or grading needs the model, so the bank pauses before its next call. A call already
     * running is not interrupted: a candidate waits at most for that one call.
     *
     * @return true when it had to wait
     */
    private boolean waitForCandidates() {
        boolean waited = false;
        while (candidateJobs.backlog() > 0 || grading.backlog() > 0) {
            if (stopEnd() != null) {
                throw new GenerationCancelledException();
            }
            waited = true;
            setPhase(BankPhase.WAITING_FOR_CANDIDATE);
            try {
                sleeper.sleep(CANDIDATE_POLL);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new GenerationCancelledException();
            }
        }
        return waited;
    }

    private End backOff() {
        int failures;
        synchronized (this) {
            failures = consecutiveFailures;
        }
        Duration delay = settings.backoffInitial().multipliedBy(1L << Math.min(failures - 1, 20));
        if (delay.compareTo(settings.backoffMax()) > 0) {
            delay = settings.backoffMax();
        }
        setPhase(BankPhase.BACKING_OFF);
        try {
            sleeper.sleep(delay);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            End stopped = stopEnd();
            return stopped != null ? stopped : new End(BankRunState.STOPPED, BankStopReason.USER, "Stopped.");
        }
        return null;
    }

    // ---- stop rules --------------------------------------------------------------------------------------------

    /** The end that applies right now because of a hard stop, Stop or an interrupt; null to go on. */
    private End stopEnd() {
        UsageMonitor.Snapshot hard = hardStop;
        if (hard != null) {
            return hardEnd(hard);
        }
        if (stopRequested || Thread.currentThread().isInterrupted()) {
            return new End(BankRunState.STOPPED, BankStopReason.USER, "Stopped.");
        }
        return null;
    }

    private End hardEnd(UsageMonitor.Snapshot snapshot) {
        String text = "Stopped: Claude usage reached " + percent(snapshot.highest()) + "% of " + describeWindow(snapshot)
                + " (hard limit " + percent(settings.hardStop()) + "%).";
        return new End(BankRunState.STOPPED, BankStopReason.USAGE_LIMIT, text);
    }

    private boolean isHard(UsageMonitor.Snapshot snapshot) {
        if (snapshot.source() == UsageMonitor.Source.NONE) {
            return false;
        }
        // A rejected watched window already counts as 1.0 in highest; an unwatched one (opus, overage) is not ours.
        return snapshot.highest() >= settings.hardStop();
    }

    /** Runs on the thread that read the usage, so it only flags and interrupts. */
    private void onUsage(UsageMonitor.Snapshot snapshot) {
        if (!isHard(snapshot)) {
            return;
        }
        synchronized (this) {
            if ((state == BankRunState.RUNNING || state == BankRunState.STOPPING) && jobThread != null
                    && hardStop == null) {
                hardStop = snapshot;
                jobThread.interrupt();
            }
        }
    }

    // ---- state changes -----------------------------------------------------------------------------------------

    private synchronized void setPhase(BankPhase next) {
        if (state == BankRunState.RUNNING || state == BankRunState.STOPPING) {
            phase = next;
        }
    }

    private synchronized void setCurrent(BankPlanner.Cell cell) {
        current = cell;
    }

    private synchronized void addCounts(int mc, int coding, int mcRejectedNow, int codingRejectedNow, int duplicatesNow) {
        mcSaved += mc;
        codingSaved += coding;
        mcRejected += mcRejectedNow;
        codingRejected += codingRejectedNow;
        duplicates += duplicatesNow;
    }

    /** A batch can succeed and still add nothing (all rejected or duplicates); too many in a row would burn quota. */
    private synchronized End recordSuccess(int saved) {
        batches++;
        consecutiveFailures = 0;
        emptyBatches = saved == 0 ? emptyBatches + 1 : 0;
        if (emptyBatches >= settings.maxEmptyBatches()) {
            return new End(BankRunState.FAILED, BankStopReason.TOO_MANY_FAILURES,
                    "No question passed the checks in the last " + settings.maxEmptyBatches() + " batches");
        }
        return null;
    }

    private synchronized End recordFailure(String text) {
        failedBatches++;
        consecutiveFailures++;
        lastErrorMessage = text;
        lastErrorAt = clock.instant();
        if (consecutiveFailures >= settings.maxFailures()) {
            return new End(BankRunState.FAILED, BankStopReason.TOO_MANY_FAILURES, "Stopped after "
                    + consecutiveFailures + " failed batches in a row. Last error: " + text);
        }
        return null;
    }

    private synchronized void finish(End end) {
        state = end.state();
        stopReason = end.reason();
        message = end.message();
        phase = null;
        current = null;
        finishedAt = clock.instant();
        jobThread = null;
        Thread.interrupted(); // leave the pool thread clean
        log.info("The question bank generator ended: {} ({}), {} batches, {} multiple-choice and {} coding questions saved",
                end.state(), end.reason(), batches, mcSaved, codingSaved);
    }

    // ---- status ------------------------------------------------------------------------------------------------

    private BankGenerationStatus buildStatus() {
        long now = clock.instant().toEpochMilli();
        BankGenerationStatus.Usage gauge = usageStatus();
        if (state == BankRunState.IDLE) {
            return new BankGenerationStatus(state, null, null, null, null, null, null, now, null, null, null, gauge);
        }
        boolean active = state == BankRunState.RUNNING || state == BankRunState.STOPPING;
        return new BankGenerationStatus(state, active ? phase : null, active ? null : stopReason,
                active ? null : message,
                new BankGenerationStatus.Options(options.levels().stream().map(Seniority::value).toList(),
                        options.targetMcPerLevel(), options.targetCodingPerLevel()),
                startedAt.toEpochMilli(), finishedAt == null ? null : finishedAt.toEpochMilli(), now,
                current == null ? null : new BankGenerationStatus.Current(current.level().value(),
                        current.level().label(), current.kind().name()),
                new BankGenerationStatus.Run(batches, failedBatches, mcSaved, codingSaved, mcRejected, codingRejected,
                        duplicates, consecutiveFailures),
                lastErrorMessage == null ? null
                        : new BankGenerationStatus.LastError(lastErrorMessage, lastErrorAt.toEpochMilli()),
                gauge);
    }

    private BankGenerationStatus.Usage usageStatus() {
        UsageMonitor.Snapshot snapshot = usage.snapshot();
        int threshold = percent(settings.threshold());
        if (snapshot.source() == UsageMonitor.Source.NONE) {
            return new BankGenerationStatus.Usage("NONE", threshold, null, null, null, List.of());
        }
        List<BankGenerationStatus.UsageWindow> windows = snapshot.windows().stream()
                .map(w -> new BankGenerationStatus.UsageWindow(w.name(), label(w.name()), percent(w.utilization()),
                        w.resetsAt() == null ? null : w.resetsAt().toEpochMilli(), w.status()))
                .toList();
        String blocking = null;
        if (snapshot.highest() >= settings.threshold()) {
            blocking = snapshot.source() == UsageMonitor.Source.ESTIMATE ? "estimate" : snapshot.blockingWindow();
        }
        return new BankGenerationStatus.Usage(snapshot.source().name(), threshold, percent(snapshot.highest()),
                blocking, snapshot.observedAt() == null ? null : snapshot.observedAt().toEpochMilli(), windows);
    }

    private static int percent(double fraction) {
        return (int) Math.round(fraction * 100);
    }

    private static String label(String window) {
        return switch (window) {
            case "five_hour" -> "5-hour session";
            case "seven_day" -> "Weekly";
            case "estimate" -> "Estimate from this app's own use";
            default -> window.replace('_', ' ');
        };
    }

    /** "the 5-hour session", or "the estimated allowance" without a CLI reading. */
    private static String describeWindow(UsageMonitor.Snapshot snapshot) {
        if (snapshot.source() == UsageMonitor.Source.ESTIMATE || snapshot.blockingWindow() == null) {
            return "the estimated allowance";
        }
        return switch (snapshot.blockingWindow()) {
            case "five_hour" -> "the 5-hour session";
            case "seven_day" -> "the weekly allowance";
            default -> "the " + label(snapshot.blockingWindow()) + " window";
        };
    }

    private static Long resetsAt(UsageMonitor.Snapshot snapshot) {
        return snapshot.windows().stream().filter(w -> w.name().equals(snapshot.blockingWindow()))
                .map(UsageMonitor.Window::resetsAt).filter(java.util.Objects::nonNull)
                .map(Instant::toEpochMilli).findFirst().orElse(null);
    }
}
