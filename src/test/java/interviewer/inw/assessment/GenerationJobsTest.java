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
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The background jobs with a fake generator that reports stages and waits on latches. */
class GenerationJobsTest {

    private static final Instant START = Instant.parse("2026-12-15T09:00:00Z");
    private static final GeneratedAssessment ASSESSMENT = new GeneratedAssessment(List.of(), null, null);

    private final MutableClock clock = new MutableClock(START);
    private final LlmClient llmClient = mock(LlmClient.class);
    private final GradingService gradingService = mock(GradingService.class);
    private final FakeGenerator generator = new FakeGenerator();
    private final FakeSource source = new FakeSource();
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
            progress.stage(GenerationStage.WRITING_OPEN_QUESTIONS);
            return ASSESSMENT;
        };

        String id = created(jobs.start(Seniority.MID, null, null));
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
                Map.entry(GenerationStage.WRITING_OPEN_QUESTIONS, "pending"));
        assertThat(running.stageLabel()).isEqualTo("Rewriting flagged questions");
        assertThat(running.queuePosition()).isNull();
        assertThat(running.message()).isNull();

        release.countDown();
        GenerationStatus done = awaitStatus(id, GenerationJob.Status.DONE);
        assertThat(states(done).values()).containsExactly("done", "done", "skipped", "done", "done");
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
        String id = created(jobs.start(Seniority.MID, null, null));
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
        String first = created(jobs.start(Seniority.JUNIOR, null, null));
        assertThat(reached.await(5, TimeUnit.SECONDS)).isTrue();
        String second = created(jobs.start(Seniority.SENIOR, null, null));
        assertThat(status(second).status()).isEqualTo(GenerationJob.Status.QUEUED);
        assertThat(status(second).queuePosition()).isEqualTo(1);
        assertThat(jobs.backlog()).isEqualTo(2);

        assertThat(jobs.cancel(second)).isTrue();

        assertThat(jobs.find(second)).isEmpty();
        assertThat(executor.getQueue()).isEmpty();
        release.countDown();
        awaitStatus(first, GenerationJob.Status.DONE);
        String third = created(jobs.start(Seniority.MID, null, null));
        awaitStatus(third, GenerationJob.Status.DONE);
        assertThat(generator.levels).containsExactly(Seniority.JUNIOR, Seniority.MID);
    }

    @Test
    void theModelsMessageIsShownWhenGeneratingFails() {
        generator.script = progress -> {
            throw new AssessmentGenerationException("The model returned an incomplete assessment. Please try again.");
        };
        String id = created(jobs.start(Seniority.MID, null, null));
        assertThat(awaitStatus(id, GenerationJob.Status.FAILED).message())
                .isEqualTo("The model returned an incomplete assessment. Please try again.");

        generator.script = progress -> {
            throw new IllegalStateException("internal detail");
        };
        String other = created(jobs.start(Seniority.MID, null, id));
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
        String id = created(jobs.start(Seniority.MID, null, null));
        assertThat(reached.await(5, TimeUnit.SECONDS)).isTrue();

        Start again = jobs.start(Seniority.MID, null, id);
        assertThat(again.outcome()).isEqualTo(Outcome.RESUMED);
        assertThat(again.status().jobId()).isEqualTo(id);
        Start other = jobs.start(Seniority.SENIOR, null, id);
        assertThat(other.outcome()).isEqualTo(Outcome.OTHER_LEVEL_ACTIVE);
        assertThat(other.status().level()).isEqualTo("mid");

        release.countDown();
        awaitStatus(id, GenerationJob.Status.FAILED);
        generator.script = progress -> ASSESSMENT;
        String senior = created(jobs.start(Seniority.SENIOR, null, id));
        assertThat(senior).isNotEqualTo(id);
        assertThat(jobs.find(id)).isEmpty();
    }

    @Test
    void aDoneJobIsResumedAndItsAssessmentClaimedOnce() {
        generator.script = progress -> ASSESSMENT;
        String id = created(jobs.start(Seniority.JUNIOR, null, null));
        awaitStatus(id, GenerationJob.Status.DONE);

        assertThat(jobs.start(Seniority.JUNIOR, null, id).outcome()).isEqualTo(Outcome.RESUMED);
        assertThat(jobs.claim(id)).containsSame(ASSESSMENT);
        assertThat(jobs.claim(id)).isEmpty();
        assertThat(jobs.find(id)).isEmpty();
    }

    @Test
    void finishedJobsExpireAfterThirtyMinutes() {
        generator.script = progress -> ASSESSMENT;
        String id = created(jobs.start(Seniority.JUNIOR, null, null));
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
            awaitStatus(created(jobs.start(Seniority.SENIOR, null, null)), GenerationJob.Status.DONE);
        }
        generator.script = progress -> ASSESSMENT;

        GenerationStatus senior = jobs.start(Seniority.SENIOR, null, null).status();
        GenerationStatus junior = jobs.start(Seniority.JUNIOR, null, null).status();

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
        String id = created(jobs.start(Seniority.MID, null, null));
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
        created(jobs.start(Seniority.MID, null, null));
        assertThat(reached.await(5, TimeUnit.SECONDS)).isTrue();
        String last = null;
        for (int i = 0; i < GenerationJobs.QUEUE_CAPACITY; i++) {
            last = created(jobs.start(Seniority.MID, null, null));
        }
        assertThat(status(last).queuePosition()).isEqualTo(GenerationJobs.QUEUE_CAPACITY);

        Start rejected = jobs.start(Seniority.MID, null, null);

        assertThat(rejected.outcome()).isEqualTo(Outcome.QUEUE_FULL);
        assertThat(rejected.status()).isNull();
        assertThat(jobs.backlog()).isEqualTo(1 + GenerationJobs.QUEUE_CAPACITY);
    }

    @Test
    void nothingIsQueuedWhenClaudeIsMissing() {
        doThrow(new LlmException("The claude command was not found. Install Claude Code or set llm.command.")).when(llmClient).checkAvailable();

        assertThatThrownBy(() -> jobs.start(Seniority.MID, null, null)).isInstanceOf(LlmException.class);
        assertThat(jobs.backlog()).isZero();
        assertThat(generator.levels).isEmpty();
    }

    // --- jobs built from the question bank ---

    private static BankPick pick(int seen, QuestionRef... refs) {
        return new BankPick(new GeneratedAssessment(List.of(), null, null), List.of(refs), seen);
    }

    private GenerationJobs withBank(boolean useBank) {
        return new GenerationJobs(generator, llmClient, gradingService, clock, executor, source, useBank);
    }

    @Test
    void aBankJobIsDoneAtOnceWithoutTheExecutorOrTheModel() {
        source.pick = user -> Optional.of(pick(1, new QuestionRef("MC", 5)));
        GenerationJobs bankJobs = withBank(true);

        Start start = bankJobs.start(Seniority.SENIOR, "alice", null);

        assertThat(start.outcome()).isEqualTo(Outcome.CREATED);
        GenerationStatus status = start.status();
        assertThat(status.status()).isEqualTo(GenerationJob.Status.DONE);
        assertThat(status.source()).isEqualTo(GenerationJob.Source.BANK);
        assertThat(status.elapsedSeconds()).isZero();
        assertThat(status.queuePosition()).isNull();
        assertThat(status.stageLabel()).isNull();
        assertThat(status.stages()).allSatisfy(stage -> assertThat(stage.state()).isEqualTo("skipped"));
        verify(llmClient, never()).checkAvailable();
        assertThat(executor.getTaskCount()).isZero();
        assertThat(generator.levels).isEmpty();
        assertThat(bankJobs.backlog()).isZero();
        assertThat(bankJobs.find(status.jobId())).isPresent();
    }

    @Test
    void aBankJobStillWorksWhenTheQueueIsFullAndClaudeIsDown() throws Exception {
        generator.script = progress -> {
            pause();
            return ASSESSMENT;
        };
        GenerationJobs bankJobs = withBank(true);
        created(bankJobs.start(Seniority.MID, "alice", null));
        assertThat(reached.await(5, TimeUnit.SECONDS)).isTrue();
        for (int i = 0; i < GenerationJobs.QUEUE_CAPACITY; i++) {
            created(bankJobs.start(Seniority.MID, "alice", null));
        }
        assertThat(bankJobs.start(Seniority.MID, "alice", null).outcome()).isEqualTo(Outcome.QUEUE_FULL);
        doThrow(new LlmException("down")).when(llmClient).checkAvailable();
        source.pick = user -> Optional.of(pick(0));

        Start start = bankJobs.start(Seniority.MID, "bob", null);

        assertThat(start.outcome()).isEqualTo(Outcome.CREATED);
        assertThat(start.status().status()).isEqualTo(GenerationJob.Status.DONE);
        assertThat(bankJobs.backlog()).isEqualTo(1 + GenerationJobs.QUEUE_CAPACITY);
    }

    @Test
    void anEmptyBankGeneratesLiveAsBefore() {
        generator.script = progress -> ASSESSMENT;
        GenerationJobs bankJobs = withBank(true);

        Start start = bankJobs.start(Seniority.MID, "alice", null);

        String id = created(start);
        assertThat(start.status().source()).isEqualTo(GenerationJob.Source.GENERATED);
        verify(llmClient).checkAvailable();
        assertThat(source.asked).containsExactly("alice");
        assertThat(awaitStatus(bankJobs, id, GenerationJob.Status.DONE).source())
                .isEqualTo(GenerationJob.Source.GENERATED);
        assertThat(generator.levels).containsExactly(Seniority.MID);
    }

    @Test
    void aFailingBankFallsBackToLiveGeneration() {
        source.pick = user -> {
            throw new IllegalStateException("database down");
        };
        generator.script = progress -> ASSESSMENT;
        GenerationJobs bankJobs = withBank(true);

        String id = created(bankJobs.start(Seniority.MID, "alice", null));

        awaitStatus(bankJobs, id, GenerationJob.Status.DONE);
        assertThat(generator.levels).containsExactly(Seniority.MID);
    }

    @Test
    void theBankIsNotReadWhenSwitchedOffOrWithoutAUser() {
        source.pick = user -> Optional.of(pick(0));
        generator.script = progress -> ASSESSMENT;
        GenerationJobs off = withBank(false);
        GenerationJobs on = withBank(true);

        created(off.start(Seniority.MID, "alice", null));
        created(on.start(Seniority.JUNIOR, null, null));

        assertThat(source.asked).isEmpty();
    }

    @Test
    void claimingMarksTheBankQuestionsServedOnceForTheJobsUser() {
        QuestionRef first = new QuestionRef("MC", 5);
        QuestionRef second = new QuestionRef("MC", 9);
        source.pick = user -> Optional.of(pick(0, first, second));
        GenerationJobs bankJobs = withBank(true);
        String id = bankJobs.start(Seniority.SENIOR, "alice", null).status().jobId();
        assertThat(source.marks).as("nothing is served before the candidate starts").isEmpty();

        assertThat(bankJobs.claim(id)).isPresent();
        assertThat(bankJobs.claim(id)).isEmpty();

        assertThat(source.marks).containsExactly(Map.entry("alice", List.of(first, second)));
    }

    @Test
    void aFailureWhileMarkingNeverFailsTheStart() {
        source.pick = user -> Optional.of(pick(0, new QuestionRef("MC", 5)));
        source.markFails = true;
        GenerationJobs bankJobs = withBank(true);
        String id = bankJobs.start(Seniority.SENIOR, "alice", null).status().jobId();

        assertThat(bankJobs.claim(id)).isPresent();
    }

    @Test
    void aDiscardedBankJobNeverMarksAnything() {
        source.pick = user -> Optional.of(pick(0, new QuestionRef("MC", 5)));
        GenerationJobs bankJobs = withBank(true);
        String cancelled = bankJobs.start(Seniority.SENIOR, "alice", null).status().jobId();
        String expired = bankJobs.start(Seniority.MID, "alice", cancelled).status().jobId();

        assertThat(bankJobs.find(cancelled)).as("replaced by the new attempt").isEmpty();
        assertThat(bankJobs.cancel(expired)).isTrue();
        assertThat(bankJobs.claim(expired)).isEmpty();
        String last = bankJobs.start(Seniority.MID, "alice", null).status().jobId();
        clock.advance(GenerationJobs.EXPIRY.plusMinutes(1));
        assertThat(bankJobs.claim(last)).isEmpty();

        assertThat(source.marks).isEmpty();
    }

    @Test
    void bankJobsDoNotChangeTheTypicalDuration() {
        source.pick = user -> Optional.of(pick(0));
        GenerationJobs bankJobs = withBank(true);
        for (int i = 0; i < 3; i++) {
            bankJobs.start(Seniority.SENIOR, "alice", null);
        }
        source.pick = user -> Optional.empty();
        generator.script = progress -> {
            clock.advance(Duration.ofSeconds(120));
            return ASSESSMENT;
        };
        awaitStatus(bankJobs, created(bankJobs.start(Seniority.SENIOR, "alice", null)), GenerationJob.Status.DONE);

        assertThat(bankJobs.start(Seniority.SENIOR, "alice", null).status().typicalSeconds()).isEqualTo(120L);
        assertThat(bankJobs.start(Seniority.JUNIOR, "alice", null).status().typicalSeconds()).isNull();
    }

    @Test
    void twoUsersStartingTogetherGetTheirOwnBankJobs() throws Exception {
        source.pick = user -> Optional.of(pick(0, new QuestionRef("MC", user.equals("alice") ? 1 : 2)));
        GenerationJobs bankJobs = withBank(true);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch go = new CountDownLatch(1);
            Future<Start> alice = pool.submit(() -> {
                go.await();
                return bankJobs.start(Seniority.SENIOR, "alice", null);
            });
            Future<Start> bob = pool.submit(() -> {
                go.await();
                return bankJobs.start(Seniority.SENIOR, "bob", null);
            });
            go.countDown();
            String aliceId = alice.get(5, TimeUnit.SECONDS).status().jobId();
            String bobId = bob.get(5, TimeUnit.SECONDS).status().jobId();

            assertThat(aliceId).isNotEqualTo(bobId);
            assertThat(bankJobs.find(aliceId).orElseThrow().username()).isEqualTo("alice");
            assertThat(bankJobs.find(bobId).orElseThrow().username()).isEqualTo("bob");
            assertThat(bankJobs.claim(aliceId)).isPresent();
            assertThat(bankJobs.claim(bobId)).isPresent();
            assertThat(source.marks).containsExactlyInAnyOrder(
                    Map.entry("alice", List.of(new QuestionRef("MC", 1))),
                    Map.entry("bob", List.of(new QuestionRef("MC", 2))));
        } finally {
            pool.shutdownNow();
        }
    }

    // --- hybrid jobs: some groups from the bank, the rest generated ---

    private static BankGroups bankChoices(QuestionRef... refs) {
        List<GeneratedAssessment.MultipleChoiceQuestion> stories = List.of(mcq("S1?", "Topic 1"), mcq("S2?", "Topic 2"),
                mcq("S3?", "Topic 3"));
        List<GeneratedAssessment.MultipleChoiceQuestion> code = List.of(mcq("C1?", "Topic 4"), mcq("C2?", "Topic 5"),
                mcq("C3?", "Topic 6"));
        List<GeneratedAssessment.MultipleChoiceQuestion> concepts = List.of(mcq("K1?", "Topic 7"), mcq("K2?", "Topic 8"),
                mcq("K3?", "Topic 9"), mcq("K4?", "Topic 10"));
        return new BankGroups(java.util.Set.of(AssessmentPart.STORY, AssessmentPart.CODE, AssessmentPart.CONCEPT),
                stories, code, concepts, null, null, List.of(refs), 1);
    }

    private static GeneratedAssessment.MultipleChoiceQuestion mcq(String text, String topic) {
        return new GeneratedAssessment.MultipleChoiceQuestion(topic, null, null, text, List.of("a", "b", "c", "d"), 0,
                "why");
    }

    private static AssessmentGenerator.GeneratedParts liveOpenQuestions() {
        GeneratedAssessment.CodeReviewQuestion review = new GeneratedAssessment.CodeReviewQuestion("Testing",
                "Live review", "Review it.", "class A { }",
                List.of(new GeneratedAssessment.ReviewIssue("BUG", "A", "wrong", "fix")));
        GeneratedAssessment.DesignQuestion design = new GeneratedAssessment.DesignQuestion("System Design",
                "Live design", "Design it.", List.of("r"), List.of(new GeneratedAssessment.RubricItem("point", 2)));
        return new AssessmentGenerator.GeneratedParts(List.of(), List.of(), List.of(), review, design);
    }

    @Test
    void aHybridJobIsMixedShowsOnlyTheLiveStagesAndMarksOnlyTheBankQuestions() throws Exception {
        QuestionRef[] refs = IntStream.rangeClosed(1, 10).mapToObj(i -> new QuestionRef("MC", i))
                .toArray(QuestionRef[]::new);
        source.groups = Optional.of(bankChoices(refs));
        generator.partsScript = (live, progress) -> {
            progress.stage(GenerationStage.WRITING_OPEN_QUESTIONS);
            pause();
            clock.advance(Duration.ofSeconds(90));
            return liveOpenQuestions();
        };
        GenerationJobs bankJobs = withBank(true);

        String id = created(bankJobs.start(Seniority.MID, "alice", null));
        assertThat(reached.await(5, TimeUnit.SECONDS)).isTrue();

        GenerationStatus running = bankJobs.status(bankJobs.find(id).orElseThrow());
        assertThat(running.status()).isEqualTo(GenerationJob.Status.RUNNING);
        assertThat(running.source()).isEqualTo(GenerationJob.Source.MIXED);
        assertThat(states(running)).containsExactly(
                Map.entry(GenerationStage.WRITING_QUESTIONS, "skipped"),
                Map.entry(GenerationStage.CHECKING_QUESTIONS, "skipped"),
                Map.entry(GenerationStage.REVIEWING, "skipped"),
                Map.entry(GenerationStage.REWRITING, "skipped"),
                Map.entry(GenerationStage.WRITING_OPEN_QUESTIONS, "current"));

        release.countDown();
        GenerationStatus done = awaitStatus(bankJobs, id, GenerationJob.Status.DONE);
        assertThat(done.source()).isEqualTo(GenerationJob.Source.MIXED);
        assertThat(states(done).values()).containsExactly("skipped", "skipped", "skipped", "skipped", "done");
        assertThat(JsonMapper.builder().build().writeValueAsString(done)).contains("\"source\":\"MIXED\"");
        assertThat(generator.liveGroups).containsExactly(java.util.Set.of(AssessmentPart.REVIEW, AssessmentPart.DESIGN));
        assertThat(generator.levels).as("no full live generation").isEmpty();
        assertThat(source.marks).as("nothing is served before the candidate starts").isEmpty();

        GeneratedAssessment claimed = bankJobs.claim(id).orElseThrow();
        assertThat(claimed.multipleChoiceQuestions()).extracting(GeneratedAssessment.MultipleChoiceQuestion::question)
                .containsExactly("C1?", "S1?", "K1?", "S2?", "C2?", "S3?", "K2?", "C3?", "K3?", "K4?");
        assertThat(claimed.codeReview().title()).isEqualTo("Live review");
        assertThat(claimed.design().title()).isEqualTo("Live design");
        assertThat(source.marks).containsExactly(Map.entry("alice", List.of(refs)));
        awaitIdle(bankJobs);
        // A hybrid is faster than a live job and would shorten "usually about N minutes".
        assertThat(bankJobs.start(Seniority.MID, "alice", null).status().typicalSeconds()).isNull();
    }

    @Test
    void aFailureOfTheLivePartFailsTheJobWithItsMessageAndMarksNothing() {
        source.groups = Optional.of(bankChoices(new QuestionRef("MC", 1)));
        generator.partsScript = (live, progress) -> {
            throw new LlmException("The model is busy. Please try again.");
        };
        GenerationJobs bankJobs = withBank(true);

        String id = created(bankJobs.start(Seniority.MID, "alice", null));

        GenerationStatus failed = awaitStatus(bankJobs, id, GenerationJob.Status.FAILED);
        assertThat(failed.message()).isEqualTo("The model is busy. Please try again.");
        assertThat(bankJobs.claim(id)).isEmpty();
        assertThat(source.marks).isEmpty();
        awaitIdle(bankJobs);
    }

    @Test
    void cancellingAHybridJobStopsItAndMarksNothing() throws Exception {
        source.groups = Optional.of(bankChoices(new QuestionRef("MC", 1)));
        AtomicBoolean stopped = new AtomicBoolean();
        generator.partsScript = (live, progress) -> {
            progress.stage(GenerationStage.WRITING_OPEN_QUESTIONS);
            pause();
            try {
                progress.stage(GenerationStage.WRITING_OPEN_QUESTIONS);
            } catch (GenerationCancelledException e) {
                stopped.set(true);
                throw e;
            }
            return liveOpenQuestions();
        };
        GenerationJobs bankJobs = withBank(true);
        String id = created(bankJobs.start(Seniority.MID, "alice", null));
        assertThat(reached.await(5, TimeUnit.SECONDS)).isTrue();

        assertThat(bankJobs.cancel(id)).isTrue();
        release.countDown();
        awaitIdle(bankJobs);

        assertThat(stopped).isTrue();
        assertThat(bankJobs.claim(id)).isEmpty();
        assertThat(source.marks).isEmpty();
    }

    @Test
    void aFullLiveJobStillWorksWhenTheBankHasNoGroupsAndRecordsItsDuration() {
        generator.script = progress -> {
            clock.advance(Duration.ofSeconds(100));
            return ASSESSMENT;
        };
        GenerationJobs bankJobs = withBank(true);

        String id = created(bankJobs.start(Seniority.MID, "alice", null));

        GenerationStatus done = awaitStatus(bankJobs, id, GenerationJob.Status.DONE);
        assertThat(done.source()).isEqualTo(GenerationJob.Source.GENERATED);
        assertThat(source.groupsAsked).containsExactly("alice");
        assertThat(generator.liveGroups).isEmpty();
        awaitIdle(bankJobs);
        assertThat(bankJobs.start(Seniority.MID, "alice", null).status().typicalSeconds()).isEqualTo(100L);
    }

    private void awaitIdle(GenerationJobs target) {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (target.backlog() > 0 && System.nanoTime() < until) {
            Thread.onSpinWait();
        }
        assertThat(target.backlog()).isZero();
    }

    private GenerationStatus awaitStatus(GenerationJobs target, String id, GenerationJob.Status expected) {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < until) {
            GenerationStatus status = target.status(target.find(id).orElseThrow());
            if (status.status() == expected) {
                return status;
            }
            Thread.onSpinWait();
        }
        throw new AssertionError("The job did not become " + expected);
    }

    /** Answers from the test's script and records what it was asked. */
    private static final class FakeSource implements QuestionSource {

        volatile Function<String, Optional<BankPick>> pick = user -> Optional.empty();
        volatile Optional<BankGroups> groups = Optional.empty();
        final List<String> groupsAsked = new CopyOnWriteArrayList<>();
        volatile boolean markFails;
        final List<String> asked = new CopyOnWriteArrayList<>();
        final List<Map.Entry<String, List<QuestionRef>>> marks = new CopyOnWriteArrayList<>();

        @Override
        public Optional<BankPick> pickFull(Seniority level, String username) {
            asked.add(username);
            return pick.apply(username);
        }

        @Override
        public Optional<BankGroups> pickGroups(Seniority level, String username,
                                               java.util.function.BiPredicate<java.util.Set<AssessmentPart>, java.util.Set<String>> plannable) {
            groupsAsked.add(username);
            return groups;
        }

        @Override
        public void markServed(String username, List<QuestionRef> refs) {
            if (markFails) {
                throw new IllegalStateException("database down");
            }
            marks.add(Map.entry(username, refs));
        }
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
        volatile java.util.function.BiFunction<java.util.Set<AssessmentPart>, GenerationProgress, GeneratedParts> partsScript;
        final List<java.util.Set<AssessmentPart>> liveGroups = new CopyOnWriteArrayList<>();

        FakeGenerator() {
            super(null, null, false);
        }

        @Override
        public GeneratedAssessment generate(Seniority seniority, GenerationProgress progress) {
            levels.add(seniority);
            return script.apply(progress);
        }

        @Override
        GeneratedParts generateParts(Seniority seniority, QuestionPlan plan, java.util.Set<AssessmentPart> live,
                                     GenerationProgress progress) {
            liveGroups.add(live);
            return partsScript.apply(live, progress);
        }
    }
}
