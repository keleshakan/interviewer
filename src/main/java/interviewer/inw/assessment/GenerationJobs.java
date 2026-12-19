package interviewer.inw.assessment;

import interviewer.inw.grading.GradingService;
import interviewer.inw.llm.LlmClient;
import interviewer.inw.llm.LlmException;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.EnumMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Prepares assessments in the background, one at a time for the whole app. One generation already runs up to four
 * {@code claude} processes at once; two generations would mean eight, which the account's rate limits and the
 * machine's memory would not take. Jobs live in memory;
 * the session keeps only the job id, and the request thread puts the finished assessment into the session (see
 * {@code AssessmentController.start}).
 */
@Service
public class GenerationJobs {

    /** Jobs that may wait behind the running one. */
    static final int QUEUE_CAPACITY = 4;

    /** A finished job nobody picked up (closed tab) is forgotten after this long. */
    static final Duration EXPIRY = Duration.ofMinutes(30);

    /** How many recent successful generations of a level makeup its typical duration. */
    static final int TYPICAL_OF_LAST = 5;

    static final String FAILED_MESSAGE = "Preparing the assessment failed. Please try again.";

    private static final Logger log = LoggerFactory.getLogger(GenerationJobs.class);

    /** What {@link #start} did with the request. */
    enum Outcome {
        /** A new job was queued. */
        CREATED,
        /** The session's job of this level is still useful (queued, running or done), e.g. after a refresh. */
        RESUMED,
        /** The session already prepares another level; the status is that job's. */
        OTHER_LEVEL_ACTIVE,
        /** Too many jobs are waiting; nothing was started. */
        QUEUE_FULL
    }

    /** @param status null for {@link Outcome#QUEUE_FULL} */
    record Start(Outcome outcome, GenerationStatus status) {
    }

    private final AssessmentGenerator generator;
    private final LlmClient llmClient;
    private final GradingService gradingService;
    private final Clock clock;
    private final ExecutorService executor;

    /** By id, in creation order, which is also the queue order. Guarded by {@code this}. */
    private final Map<String, GenerationJob> jobs = new LinkedHashMap<>();
    /** Recent successful durations in seconds, newest last. Guarded by {@code this}. */
    private final Map<Seniority, Deque<Long>> durations = new EnumMap<>(Seniority.class);
    /** Jobs queued or still occupying the generation thread (a canceled one runs until its model call ends). */
    private final AtomicInteger busy = new AtomicInteger();

    @Autowired
    public GenerationJobs(AssessmentGenerator generator, LlmClient llmClient, GradingService gradingService,
                          Clock clock) {
        // One daemon thread, so it never blocks shutdown; the bounded queue keeps waiting times reasonable.
        this(generator, llmClient, gradingService, clock, new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(QUEUE_CAPACITY), Thread.ofPlatform().name("generation-", 0).daemon().factory()));
    }

    /** With a given executor, so tests control when jobs run. */
    GenerationJobs(AssessmentGenerator generator, LlmClient llmClient, GradingService gradingService, Clock clock,
                   ExecutorService executor) {
        this.generator = generator;
        this.llmClient = llmClient;
        this.gradingService = gradingService;
        this.clock = clock;
        this.executor = executor;
    }

    /**
     * Resumes the session's job ({@code currentJobId}, may be null) when it is of this level and still useful;
     * refuses when it is an active job of another level; otherwise drops it and queues a new job, after checking
     * that the claude command is available.
     *
     * @throws LlmException when the claude command is missing (nothing is queued)
     */
    Start start(Seniority level, String currentJobId) {
        synchronized (this) {
            expire();
            GenerationJob current = currentJobId == null ? null : jobs.get(currentJobId);
            if (current != null) {
                GenerationJob.Status status = current.status();
                if (current.level() == level && (status.active() || status == GenerationJob.Status.DONE)) {
                    return new Start(Outcome.RESUMED, status(current));
                }
                if (current.level() != level && status.active()) {
                    return new Start(Outcome.OTHER_LEVEL_ACTIVE, status(current));
                }
                // A finished job of another level, or a failed or cancelled one: the new job replaces it.
                jobs.remove(current.id());
            }
        }
        // Outside the lock: the check is cheap, but keep it out of the lock.
        llmClient.checkAvailable();

        GenerationJob job = new GenerationJob(UUID.randomUUID().toString(), level, GenerationJob.Source.GENERATED,
                clock.instant());
        synchronized (this) {
            jobs.put(job.id(), job);
            busy.incrementAndGet();
            // The job's lock is held until the future is stored, so a cancel always finds it.
            synchronized (job) {
                try {
                    job.setFuture(executor.submit(() -> run(job)));
                } catch (RejectedExecutionException e) {
                    jobs.remove(job.id());
                    busy.decrementAndGet();
                    log.warn("The generation queue is full; a {} assessment was not started", level.value());
                    return new Start(Outcome.QUEUE_FULL, null);
                }
            }
            return new Start(Outcome.CREATED, status(job));
        }
    }

    synchronized Optional<GenerationJob> find(String id) {
        expire();
        return Optional.ofNullable(id == null ? null : jobs.get(id));
    }

    /** What the page shows for this job. */
    synchronized GenerationStatus status(GenerationJob job) {
        return job.view(clock.instant(), typicalSeconds(job.level()), queuePosition(job),
                gradingService.backlog() > 0);
    }

    /**
     * Stops a job: a queued one is removed and never runs, a running one is canceled (its thread interrupted) and
     * kept until it expires, a finished one is removed with its result.
     *
     * @return false when there is no such job
     */
    synchronized boolean cancel(String id) {
        expire();
        GenerationJob job = id == null ? null : jobs.get(id);
        if (job == null) {
            return false;
        }
        GenerationJob.Status before = job.cancel(clock.instant());
        if (before == GenerationJob.Status.RUNNING) {
            log.info("Cancelled the {} assessment being prepared", job.level().value());
        } else {
            jobs.remove(id);
            if (before == GenerationJob.Status.QUEUED) {
                busy.decrementAndGet();
                // The canceled task would otherwise hold a queue place until the thread reaches it.
                if (executor instanceof ThreadPoolExecutor pool) {
                    pool.purge();
                }
            }
        }
        return true;
    }

    /** Takes a DONE job's assessment and forgets the job; empty when it is not done (or was already claimed). */
    synchronized Optional<GeneratedAssessment> claim(String id) {
        expire();
        GenerationJob job = id == null ? null : jobs.get(id);
        if (job == null) {
            return Optional.empty();
        }
        Optional<GeneratedAssessment> assessment = job.take();
        assessment.ifPresent(a -> jobs.remove(id));
        return assessment;
    }

    /** Jobs waiting for or using the generation thread. */
    int backlog() {
        return busy.get();
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    private void run(GenerationJob job) {
        if (!job.begin(clock.instant())) {
            return; // cancelled while queued; cancel() already counted it out
        }
        try {
            GeneratedAssessment assessment = generator.generate(job.level(), job::stage);
            Optional<Duration> took = job.succeed(assessment, clock.instant());
            took.ifPresent(duration -> {
                recordDuration(job.level(), duration);
                log.info("Prepared a {} assessment in {} s", job.level().value(), duration.toSeconds());
            });
        } catch (GenerationCancelledException e) {
            job.stopped(clock.instant());
            log.info("Preparing a {} assessment stopped after a cancel", job.level().value());
        } catch (LlmException e) {
            // Includes AssessmentGenerationException; both messages are written for the user.
            log.warn("Preparing a {} assessment failed: {}", job.level().value(), e.getMessage());
            job.fail(e.getMessage(), clock.instant());
        } catch (RuntimeException e) {
            log.warn("Preparing a {} assessment failed", job.level().value(), e);
            job.fail(FAILED_MESSAGE, clock.instant());
        } finally {
            // An Error must not leave the page polling a job that stays RUNNING forever.
            job.fail(FAILED_MESSAGE, clock.instant());
            busy.decrementAndGet();
        }
    }

    private synchronized void recordDuration(Seniority level, Duration duration) {
        Deque<Long> recent = durations.computeIfAbsent(level, l -> new ArrayDeque<>());
        recent.addLast(duration.toSeconds());
        while (recent.size() > TYPICAL_OF_LAST) {
            recent.removeFirst();
        }
    }

    private Long typicalSeconds(Seniority level) {
        Deque<Long> recent = durations.get(level);
        if (recent == null || recent.isEmpty()) {
            return null;
        }
        return Math.round(recent.stream().mapToLong(Long::longValue).average().orElse(0));
    }

    /** Every job ahead of this one, the running one included; null unless the job is queued. */
    private Integer queuePosition(GenerationJob job) {
        if (job.status() != GenerationJob.Status.QUEUED) {
            return null;
        }
        int ahead = 0;
        boolean before = true;
        for (GenerationJob other : jobs.values()) {
            if (other == job) {
                before = false;
                continue;
            }
            GenerationJob.Status status = other.status();
            if (status == GenerationJob.Status.RUNNING || before && status == GenerationJob.Status.QUEUED) {
                ahead++;
            }
        }
        return Math.max(1, ahead);
    }

    /** Forgets jobs that finished more than {@link #EXPIRY} ago. */
    private void expire() {
        Instant cutoff = clock.instant().minus(EXPIRY);
        jobs.values().removeIf(generationJob -> generationJob.finishedBefore(cutoff));
    }
}
