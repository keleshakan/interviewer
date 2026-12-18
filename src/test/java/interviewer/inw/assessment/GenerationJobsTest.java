package interviewer.inw.assessment;

import interviewer.inw.assessment.GenerationJobs.Outcome;
import interviewer.inw.assessment.GenerationJobs.Start;
import interviewer.inw.grading.GradingService;
import interviewer.inw.llm.LlmClient;
import interviewer.inw.llm.LlmException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The background jobs with a fake generator that reports stages and waits on latches. */
class GenerationJobsTest {

    private static final Instant START = Instant.parse("2026-12-15T09:00:00Z");
    private static final GeneratedAssessment ASSESSMENT = new GeneratedAssessment(List.of(), List.of());

    private final MutableClock clock = new MutableClock(START);
    private final LlmClient llmClient = mock(LlmClient.class);
    private final GradingService gradingService = mock(GradingService.class);
    private final FakeGenerator generator = new FakeGenerator();
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(GenerationJobs.QUEUE_CAPACITY));
    private final GenerationJobs jobs = new GenerationJobs(generator, llmClient, gradingService, clock, executor);

    /** Reached and released by blocking scripts. */
    private final CountDownLatch reached = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);

    @AfterEach
    void stop() {
        release.countDown();
        executor.shutdownNow();
    }

    @Test
    void stagesAreDoneCurrentPendingOrSkipped() throws Exception {
        generator.script = progress -> {
            progress.stage(GenerationStage.WRITING_QUESTIONS);
            progress.stage(GenerationStage.CHECKING_QUESTIONS);
            progress.stage(GenerationStage.REWRITING); // the review was off
            pause();
            progress.stage(GenerationStage.WRITING_CODING);
            progress.stage(GenerationStage.TESTING_CODING);
            return ASSESSMENT;
        };

        String id = created(jobs.start(Seniority.MID, null));
        assertThat(reached.await(5, TimeUnit.SECONDS)).isTrue();

        GenerationStatus running = status(id);
        assertThat(running.status()).isEqualTo(GenerationJob.Status.RUNNING);
        assertThat(running.source()).isEqualTo(GenerationJob.Source.GENERATED);
        assertThat(running.level()).isEqualTo("mid");
        assertThat(running.levelLabel()).isEqualTo("Mid-Level");
        assertThat(states(running)).containsExactly(
                Map.entry(GenerationStage.WRITING_QUESTIONS, "done"),
                Map.entry(GenerationStage.CHECKING_QUESTIONS, "done"),
                Map.entry(GenerationStage.REVIEWING, "skipped"),
                Map.entry(GenerationStage.REWRITING, "current"),
                Map.entry(GenerationStage.WRITING_CODING, "pending"),
                Map.entry(GenerationStage.TESTING_CODING, "pending"));
        assertThat(running.stageLabel()).isEqualTo("Rewriting flagged questions");
        assertThat(running.queuePosition()).isNull();
        assertThat(running.message()).isNull();

        release.countDown();
        GenerationStatus done = awaitStatus(id, GenerationJob.Status.DONE);
        assertThat(states(done).values()).containsExactly("done", "done", "skipped", "done", "done", "done");
        assertThat(done.stageLabel()).isNull();
        // The job is DONE a moment before the thread lets go of it.
        awaitIdle();
    }

    @Test
    void cancellingARunningJobInterruptsItAndTheNextStageThrows() throws Exception {
        AtomicBoolean interrupted = new AtomicBoolean();
        AtomicBoolean stopped = new AtomicBoolean();
        CountDownLatch finished = new CountDownLatch(1);
        generator.script = progress -> {
            progress.stage(GenerationStage.WRITING_QUESTIONS);
            reached.countDown();
            try {
                // Stands for a model request in flight.
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                interrupted.set(true);
                Thread.currentThread().interrupt();
            }
            try {
                progress.stage(GenerationStage.CHECKING_QUESTIONS);
                return ASSESSMENT;
            } catch (GenerationCancelledException e) {
                stopped.set(true);
                throw e;
            } finally {
                finished.countDown();
            }
        };
        String id = created(jobs.start(Seniority.MID, null));
        assertThat(reached.await(5, TimeUnit.SECONDS)).isTrue();

        assertThat(jobs.cancel(id)).isTrue();

        assertThat(finished.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(interrupted).isTrue();
        assertThat(stopped).isTrue();
        assertThat(awaitStatus(id, GenerationJob.Status.CANCELLED).message()).isNull();
        assertThat(jobs.claim(id)).isEmpty();
        awaitIdle();
    }

    @Test
    void aJobCancelledWhileQueuedNeverRuns() throws Exception {
        generator.script = progress -> {
            pause();
            return ASSESSMENT;
        };
        String first = created(jobs.start(Seniority.JUNIOR, null));
        assertThat(reached.await(5, TimeUnit.SECONDS)).isTrue();
        String second = created(jobs.start(Seniority.SENIOR, null));
        assertThat(status(second).status()).isEqualTo(GenerationJob.Status.QUEUED);
        assertThat(status(second).queuePosition()).isEqualTo(1);
        assertThat(jobs.backlog()).isEqualTo(2);

        assertThat(jobs.cancel(second)).isTrue();

        assertThat(jobs.find(second)).isEmpty();
        assertThat(executor.getQueue()).isEmpty();
        release.countDown();
        awaitStatus(first, GenerationJob.Status.DONE);
        String third = created(jobs.start(Seniority.MID, null));
        awaitStatus(third, GenerationJob.Status.DONE);
        assertThat(generator.levels).containsExactly(Seniority.JUNIOR, Seniority.MID);
    }

    @Test
    void theModelsMessageIsShownWhenGeneratingFails() {
        generator.script = progress -> {
            throw new AssessmentGenerationException("The model returned an incomplete assessment. Please try again.");
        };
        String id = created(jobs.start(Seniority.MID, null));
        assertThat(awaitStatus(id, GenerationJob.Status.FAILED).message())
                .isEqualTo("The model returned an incomplete assessment. Please try again.");

        generator.script = progress -> {
            throw new IllegalStateException("internal detail");
        };
        String other = created(jobs.start(Seniority.MID, id));
        assertThat(awaitStatus(other, GenerationJob.Status.FAILED).message()).isEqualTo(GenerationJobs.FAILED_MESSAGE);
        assertThat(jobs.find(id)).as("replaced by the new attempt").isEmpty();
    }

    @Test
    void theSameLevelIsResumedAndAnotherLevelIsRefusedWhileActive() throws Exception {
        generator.script = progress -> {
            progress.stage(GenerationStage.WRITING_QUESTIONS);
            pause();
            throw new LlmException("down");
        };
        String id = created(jobs.start(Seniority.MID, null));
        assertThat(reached.await(5, TimeUnit.SECONDS)).isTrue();

        Start again = jobs.start(Seniority.MID, id);
        assertThat(again.outcome()).isEqualTo(Outcome.RESUMED);
        assertThat(again.status().jobId()).isEqualTo(id);
        Start other = jobs.start(Seniority.SENIOR, id);
        assertThat(other.outcome()).isEqualTo(Outcome.OTHER_LEVEL_ACTIVE);
        assertThat(other.status().level()).isEqualTo("mid");

        release.countDown();
        awaitStatus(id, GenerationJob.Status.FAILED);
        generator.script = progress -> ASSESSMENT;
        String senior = created(jobs.start(Seniority.SENIOR, id));
        assertThat(senior).isNotEqualTo(id);
        assertThat(jobs.find(id)).isEmpty();
    }

    @Test
    void aDoneJobIsResumedAndItsAssessmentClaimedOnce() {
        generator.script = progress -> ASSESSMENT;
        String id = created(jobs.start(Seniority.JUNIOR, null));
        awaitStatus(id, GenerationJob.Status.DONE);

        assertThat(jobs.start(Seniority.JUNIOR, id).outcome()).isEqualTo(Outcome.RESUMED);
        assertThat(jobs.claim(id)).containsSame(ASSESSMENT);
        assertThat(jobs.claim(id)).isEmpty();
        assertThat(jobs.find(id)).isEmpty();
    }

    @Test
    void finishedJobsExpireAfterThirtyMinutes() {
        generator.script = progress -> ASSESSMENT;
        String id = created(jobs.start(Seniority.JUNIOR, null));
        awaitStatus(id, GenerationJob.Status.DONE);

        clock.advance(GenerationJobs.EXPIRY.minusMinutes(1));
        assertThat(jobs.find(id)).isPresent();
        clock.advance(Duration.ofMinutes(2));
        assertThat(jobs.find(id)).isEmpty();
        assertThat(jobs.claim(id)).isEmpty();
    }

    @Test
    void theTypicalDurationIsTheAverageOfRecentGenerationsOfTheLevel() {
        for (int seconds : new int[] {100, 200}) {
            generator.script = progress -> {
                clock.advance(Duration.ofSeconds(seconds));
                return ASSESSMENT;
            };
            awaitStatus(created(jobs.start(Seniority.SENIOR, null)), GenerationJob.Status.DONE);
        }
        generator.script = progress -> ASSESSMENT;

        GenerationStatus senior = jobs.start(Seniority.SENIOR, null).status();
        GenerationStatus junior = jobs.start(Seniority.JUNIOR, null).status();

        assertThat(senior.typicalSeconds()).isEqualTo(150L);
        assertThat(junior.typicalSeconds()).isNull();
    }

    @Test
    void elapsedTimeAndModelBusyComeFromTheServer() throws Exception {
        when(gradingService.backlog()).thenReturn(1);
        generator.script = progress -> {
            pause();
            return ASSESSMENT;
        };
        String id = created(jobs.start(Seniority.MID, null));
        assertThat(reached.await(5, TimeUnit.SECONDS)).isTrue();
        clock.advance(Duration.ofSeconds(95));

        GenerationStatus status = status(id);

        assertThat(status.elapsedSeconds()).isEqualTo(95);
        assertThat(status.modelBusy()).isTrue();
    }

    @Test
    void aFullQueueRejectsNewJobs() throws Exception {
        generator.script = progress -> {
            pause();
            return ASSESSMENT;
        };
        created(jobs.start(Seniority.MID, null));
        assertThat(reached.await(5, TimeUnit.SECONDS)).isTrue();
        String last = null;
        for (int i = 0; i < GenerationJobs.QUEUE_CAPACITY; i++) {
            last = created(jobs.start(Seniority.MID, null));
        }
        assertThat(status(last).queuePosition()).isEqualTo(GenerationJobs.QUEUE_CAPACITY);

        Start rejected = jobs.start(Seniority.MID, null);

        assertThat(rejected.outcome()).isEqualTo(Outcome.QUEUE_FULL);
        assertThat(rejected.status()).isNull();
        assertThat(jobs.backlog()).isEqualTo(1 + GenerationJobs.QUEUE_CAPACITY);
    }

    @Test
    void nothingIsQueuedWhenClaudeIsMissing() {
        doThrow(new LlmException("The claude command was not found. Install Claude Code or set llm.command.")).when(llmClient).checkAvailable();

        assertThatThrownBy(() -> jobs.start(Seniority.MID, null)).isInstanceOf(LlmException.class);
        assertThat(jobs.backlog()).isZero();
        assertThat(generator.levels).isEmpty();
    }

    private void pause() {
        reached.countDown();
        try {
            release.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String created(Start start) {
        assertThat(start.outcome()).isEqualTo(Outcome.CREATED);
        return start.status().jobId();
    }

    private GenerationStatus status(String id) {
        return jobs.status(jobs.find(id).orElseThrow());
    }

    private GenerationStatus awaitStatus(String id, GenerationJob.Status expected) {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < until) {
            GenerationStatus status = status(id);
            if (status.status() == expected) {
                return status;
            }
            Thread.onSpinWait();
        }
        throw new AssertionError("The job did not become " + expected + ": " + status(id));
    }

    private void awaitIdle() {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (jobs.backlog() > 0 && System.nanoTime() < until) {
            Thread.onSpinWait();
        }
        assertThat(jobs.backlog()).isZero();
    }

    private static Map<GenerationStage, String> states(GenerationStatus status) {
        return status.stages().stream().collect(Collectors.toMap(GenerationStatus.StageView::key,
                GenerationStatus.StageView::state, (a, b) -> a, java.util.LinkedHashMap::new));
    }

    /** Runs the test's script instead of calling the model. */
    private static final class FakeGenerator extends AssessmentGenerator {

        volatile Function<GenerationProgress, GeneratedAssessment> script;
        final List<Seniority> levels = new CopyOnWriteArrayList<>();

        FakeGenerator() {
            super(null, null, false);
        }

        @Override
        public GeneratedAssessment generate(Seniority seniority, GenerationProgress progress) {
            levels.add(seniority);
            return script.apply(progress);
        }
    }
}
