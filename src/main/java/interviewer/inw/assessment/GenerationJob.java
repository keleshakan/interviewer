package interviewer.inw.assessment;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Future;

/**
 * One assessment being prepared for one session. The generation thread and request threads both touch it, so every
 * state change is synchronized on the job.
 */
final class GenerationJob {

    enum Status {
        QUEUED, RUNNING, DONE, FAILED, CANCELLED;

        boolean active() {
            return this == QUEUED || this == RUNNING;
        }
    }

    /**
     * Where the assessment comes from. A queued live job starts as GENERATED; a job built from the bank at once is
     * BANK. MIXED is for a live job that also uses bank groups.
     */
    enum Source {
        GENERATED, BANK, MIXED
    }

    private final String id;
    private final Seniority level;
    /** Whose bank history decides which stored questions are new; null when unknown (then the bank is not used). */
    private final String username;
    private final Instant createdAt;
    private Source source;
    /** The stored questions in the result, kept on the server to record them as served when the candidate starts. */
    private List<QuestionRef> refs = List.of();

    private Status status = Status.QUEUED;
    private GenerationStage current;
    private final Set<GenerationStage> done = EnumSet.noneOf(GenerationStage.class);
    private final Set<GenerationStage> skipped = EnumSet.noneOf(GenerationStage.class);
    private String message;
    private GeneratedAssessment result;
    private Future<?> future;
    private Instant startedAt;
    private Instant finishedAt;

    GenerationJob(String id, Seniority level, Source source, String username, Instant createdAt) {
        this.id = id;
        this.level = level;
        this.source = source;
        this.username = username;
        this.createdAt = createdAt;
    }

    GenerationJob(String id, Seniority level, Source source, Instant createdAt) {
        this(id, level, source, null, createdAt);
    }

    String id() {
        return id;
    }

    String username() {
        return username;
    }

    synchronized Source source() {
        return source;
    }

    /** The stored questions in the result; empty for a live job and once the result was taken. */
    synchronized List<QuestionRef> refs() {
        return refs;
    }

    /** A running job learned that some of its groups come from the bank, so the page can say so while it waits. */
    synchronized void source(Source from) {
        if (status.active()) {
            source = from;
        }
    }

    Seniority level() {
        return level;
    }

    Instant createdAt() {
        return createdAt;
    }

    synchronized Status status() {
        return status;
    }

    synchronized String message() {
        return message;
    }

    synchronized void setFuture(Future<?> future) {
        this.future = future;
    }

    /** Moves a queued job to RUNNING; false when it was cancelled while waiting, so it must not run. */
    synchronized boolean begin(Instant now) {
        if (status != Status.QUEUED) {
            return false;
        }
        status = Status.RUNNING;
        startedAt = now;
        return true;
    }

    /**
     * Records that {@code stage} started: the stage before it is done, earlier ones that never started are skipped.
     *
     * @throws GenerationCancelledException when the job was cancelled, which stops the generation here
     */
    synchronized void stage(GenerationStage stage) {
        if (status == Status.CANCELLED || Thread.currentThread().isInterrupted()) {
            throw new GenerationCancelledException();
        }
        if (status != Status.RUNNING) {
            return;
        }
        if (current != null) {
            done.add(current);
        }
        skipEarlierThan(stage);
        current = stage;
    }

    /**
     * Keeps the result unless the job was cancelled meanwhile.
     *
     * @return how long the generation ran, or empty when the result was not kept
     */
    synchronized Optional<Duration> succeed(GeneratedAssessment assessment, Instant now) {
        return succeed(assessment, List.of(), source, now);
    }

    /** As above, for an assessment that may contain stored questions ({@code questionRefs}, of source {@code from}). */
    synchronized Optional<Duration> succeed(GeneratedAssessment assessment, List<QuestionRef> questionRefs,
                                            Source from, Instant now) {
        if (status != Status.RUNNING) {
            return Optional.empty();
        }
        refs = List.copyOf(questionRefs);
        source = from;
        if (current != null) {
            done.add(current);
            current = null;
        }
        for (GenerationStage stage : GenerationStage.values()) {
            if (!done.contains(stage)) {
                skipped.add(stage);
            }
        }
        result = assessment;
        status = Status.DONE;
        finishedAt = now;
        return Optional.of(Duration.between(startedAt, now));
    }

    /** A queued job that was built at once (no generation thread): DONE with every stage skipped. */
    synchronized void completed(GeneratedAssessment assessment, List<QuestionRef> questionRefs, Source from,
                                Instant now) {
        if (status != Status.QUEUED) {
            return;
        }
        skipped.addAll(EnumSet.allOf(GenerationStage.class));
        result = assessment;
        refs = List.copyOf(questionRefs);
        source = from;
        status = Status.DONE;
        startedAt = now;
        finishedAt = now;
    }

    /** A failure after a cancel is the cancel showing up, so the job stays CANCELLED. */
    synchronized void fail(String reason, Instant now) {
        if (status == Status.RUNNING || status == Status.QUEUED) {
            status = Status.FAILED;
            message = reason;
            finishedAt = now;
        }
    }

    /** The generation stopped because of a cancel (or an interrupt without one, such as a shutdown). */
    synchronized void stopped(Instant now) {
        if (status.active()) {
            status = Status.CANCELLED;
            finishedAt = now;
        }
    }

    /**
     * Cancels a queued or running job: a queued one never runs, a running one is interrupted, so a waiting or
     * running model request ends and the next stage throws {@link GenerationCancelledException}.
     *
     * @return the status before the cancel
     */
    synchronized Status cancel(Instant now) {
        Status before = status;
        if (status.active()) {
            status = Status.CANCELLED;
            finishedAt = now;
            if (future != null) {
                future.cancel(before == Status.RUNNING);
            }
        }
        return before;
    }

    /** Hands out the result of a DONE job once; afterwards the job holds nothing. */
    synchronized Optional<GeneratedAssessment> take() {
        if (status != Status.DONE || result == null) {
            return Optional.empty();
        }
        GeneratedAssessment taken = result;
        result = null;
        refs = List.of();
        return Optional.of(taken);
    }

    /** Finished (DONE, FAILED or CANCELLED) before {@code time}. */
    synchronized boolean finishedBefore(Instant time) {
        return finishedAt != null && finishedAt.isBefore(time);
    }

    synchronized GenerationStatus view(Instant now, Long typicalSeconds, Integer queuePosition, boolean modelBusy) {
        List<GenerationStatus.StageView> stages = new ArrayList<>();
        for (GenerationStage stage : GenerationStage.values()) {
            stages.add(new GenerationStatus.StageView(stage, stage.label(), stateOf(stage)));
        }
        Instant end = finishedAt != null ? finishedAt : now;
        long elapsed = Math.max(0, Duration.between(createdAt, end).toSeconds());
        return new GenerationStatus(id, level.value(), level.label(), status, source, List.copyOf(stages),
                status == Status.RUNNING && current != null ? current.label() : null, elapsed, typicalSeconds,
                status == Status.QUEUED ? queuePosition : null, modelBusy,
                status == Status.FAILED ? message : null);
    }

    private String stateOf(GenerationStage stage) {
        if (done.contains(stage)) {
            return "done";
        }
        if (skipped.contains(stage)) {
            return "skipped";
        }
        return stage == current ? "current" : "pending";
    }

    private void skipEarlierThan(GenerationStage stage) {
        for (GenerationStage earlier : GenerationStage.values()) {
            if (earlier.compareTo(stage) >= 0) {
                break;
            }
            if (!done.contains(earlier)) {
                skipped.add(earlier);
            }
        }
    }
}
