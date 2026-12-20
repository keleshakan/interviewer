package interviewer.inw.bank;

import interviewer.inw.assessment.AssessmentGenerator;
import interviewer.inw.assessment.GeneratedAssessment;
import interviewer.inw.assessment.GeneratedBatch;
import interviewer.inw.assessment.GeneratedBatch.Kind;
import interviewer.inw.assessment.GenerationCancelledException;
import interviewer.inw.assessment.GenerationJobs;
import interviewer.inw.assessment.GenerationProgress;
import interviewer.inw.assessment.GenerationStage;
import interviewer.inw.assessment.Seniority;
import interviewer.inw.grading.GradingService;
import interviewer.inw.llm.LlmClient;
import interviewer.inw.llm.LlmException;
import interviewer.inw.llm.LlmNotSignedInException;
import interviewer.inw.llm.LlmUsageLimitException;
import interviewer.inw.llm.UsageMonitor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The bank job with a fake generator, a fake bank and a usage monitor the test feeds by hand. No model is called. */
class BankGenerationServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-19T10:00:00Z");

    /** A clock the test moves by hand. */
    private static final class TestClock extends Clock {
        private volatile Instant now = NOW;

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }

    /** Keeps what is saved in memory and refuses exact repeats, like the real bank does. */
    private static final class FakeBank extends QuestionBank {
        private final Set<String> hashes = new HashSet<>();
        private final Map<Seniority, int[]> counts = new EnumMap<>(Seniority.class);
        private final List<String> saveLog = new CopyOnWriteArrayList<>();

        FakeBank() {
            super(null, null, Clock.systemUTC(), "test-model");
        }

        void preload(Seniority level, int story, int code, int concept, int coding) {
            counts.put(level, new int[] {story, code, concept, coding});
        }

        @Override
        public synchronized SaveResult saveMultipleChoice(Seniority level, List<McItem> items) {
            int saved = 0;
            int duplicates = 0;
            int[] row = counts.computeIfAbsent(level, key -> new int[4]);
            for (McItem item : items) {
                if (hashes.add(ContentHash.multipleChoice(item.scenario(), item.code(), item.question()))) {
                    row[List.of("story", "code", "concept").indexOf(item.group())]++;
                    saved++;
                } else {
                    duplicates++;
                }
            }
            saveLog.add("mc " + level + " " + saved);
            return new SaveResult(saved, duplicates);
        }

        @Override
        public synchronized SaveResult saveCoding(Seniority level, List<CodingItem> items) {
            int saved = 0;
            int duplicates = 0;
            for (CodingItem item : items) {
                if (hashes.add(ContentHash.coding(item.question().title(), item.question().description()))) {
                    counts.computeIfAbsent(level, key -> new int[4])[3]++;
                    saved++;
                } else {
                    duplicates++;
                }
            }
            saveLog.add("coding " + level + " " + saved);
            return new SaveResult(saved, duplicates);
        }

        @Override
        public synchronized BankCounts counts() {
            Map<Seniority, BankCounts.Level> levels = new EnumMap<>(Seniority.class);
            counts.forEach((level, c) -> levels.put(level, new BankCounts.Level(c[0], c[1], c[2], c[3])));
            return new BankCounts(levels);
        }

        synchronized int total() {
            return counts.values().stream().mapToInt(c -> c[0] + c[1] + c[2] + c[3]).sum();
        }
    }

    /** What the fake model does on its call number n (1-based); the default writes a clean batch. */
    private interface Behaviour {
        GeneratedBatch generate(int call, Seniority level, Kind kind, GenerationProgress progress) throws Exception;
    }

    private final JsonMapper mapper = JsonMapper.builder().build();
    private final TestClock clock = new TestClock();
    private final UsageMonitor usage = new UsageMonitor(clock, 0);
    private final FakeBank bank = new FakeBank();
    private final AssessmentGenerator generator = mock(AssessmentGenerator.class);
    private final GenerationJobs candidateJobs = mock(GenerationJobs.class);
    private final GradingService grading = mock(GradingService.class);
    private final LlmClient llmClient = mock(LlmClient.class);
    private final AtomicInteger candidateBacklog = new AtomicInteger();
    private final AtomicInteger gradingBacklog = new AtomicInteger();
    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicInteger unique = new AtomicInteger();
    private final List<Duration> sleeps = new CopyOnWriteArrayList<>();
    private final ExecutorService executor = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().name("bank-test").daemon().factory());
    private volatile Behaviour behaviour = (call, level, kind, progress) -> clean(level, kind);

    private BankGenerationService service = build(true);

    BankGenerationServiceTest() {
        when(generator.isReviewEnabled()).thenReturn(true);
        when(candidateJobs.backlog()).thenAnswer(inv -> candidateBacklog.get());
        when(grading.backlog()).thenAnswer(inv -> gradingBacklog.get());
        when(generator.generateBatch(any(), any(), any())).thenAnswer(inv -> {
            int call = calls.incrementAndGet();
            return behaviour.generate(call, inv.getArgument(0), inv.getArgument(1), inv.getArgument(2));
        });
    }

    @AfterEach
    void stopEverything() {
        service.stop();
        executor.shutdownNow();
    }

    private BankGenerationService build(boolean enabled) {
        return new BankGenerationService(generator, bank, usage, candidateJobs, grading, llmClient, clock,
                new BankGenerationService.Settings(enabled, 0.80, 0.95, 5, 10, Duration.ofSeconds(30),
                        Duration.ofMinutes(5)),
                executor, duration -> {
                    sleeps.add(duration);
                    Thread.sleep(2); // keeps the thread interruptible without really waiting
                }, new Random(3));
    }

    // ---- helpers -----------------------------------------------------------------------------------------------

    private GeneratedBatch clean(Seniority level, Kind kind) {
        int n = unique.incrementAndGet();
        if (kind == Kind.CODING) {
            List<GeneratedBatch.CheckedCoding> coding = List.of(codingItem(n + "a"), codingItem(n + "b"));
            return new GeneratedBatch(level, kind, 2, List.of(), coding, false);
        }
        int size = kind == Kind.CONCEPT ? 4 : 3;
        List<GeneratedBatch.CheckedQuestion> mc = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            mc.add(question(kind, "Question number " + n + " part " + i + " about topic " + kind));
        }
        return new GeneratedBatch(level, kind, size, mc, List.of(), false);
    }

    private static GeneratedBatch.CheckedQuestion question(Kind kind, String text) {
        return new GeneratedBatch.CheckedQuestion(kind.name().toLowerCase(), "kind", false, "Collections", null, null,
                text, "right", List.of("wrong one", "wrong two", "wrong three"), "because", false);
    }

    private static GeneratedBatch.CheckedCoding codingItem(String id) {
        return new GeneratedBatch.CheckedCoding("Stack", new GeneratedAssessment.CodingQuestion("Title " + id,
                "Easy", "Description of problem " + id, List.of("n"),
                List.of(new GeneratedAssessment.Example("1", "1")), "n up to 10", "class S {}", "harness", "reference",
                List.of(new GeneratedAssessment.TestCase("1", "1"), new GeneratedAssessment.TestCase("2", "2"),
                        new GeneratedAssessment.TestCase("3", "3"))));
    }

    private static BankRunOptions options(Seniority... levels) {
        return new BankRunOptions(List.of(levels), null, null, true);
    }

    private void observe(double utilization) {
        observe("five_hour", utilization, NOW.plus(Duration.ofHours(2)), "allowed");
    }

    private void observe(String window, double utilization, Instant resetsAt, String status) {
        usage.observeRateLimit(mapper.readTree("""
                {"rateLimitType": "%s", "utilization": %s, "resetsAt": %d, "status": "%s"}"""
                .formatted(window, utilization, resetsAt.getEpochSecond(), status)));
    }

    private static void waitUntil(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("timed out waiting");
            }
            try {
                Thread.sleep(5);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        }
    }

    private void waitForState(BankRunState expected) {
        waitUntil(() -> service.status().state() == expected);
    }

    /** Blocks like a running model call until the job thread is interrupted. */
    private static GeneratedBatch blockUntilInterrupted() {
        try {
            new CountDownLatch(1).await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GenerationCancelledException();
        }
        throw new IllegalStateException("not reached");
    }

    private static void assertRefused(Runnable action, int status, String code) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(BankStartException.class, e -> {
            assertThat(e.status()).isEqualTo(status);
            assertThat(e.code()).isEqualTo(code);
        });
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    // ---- tests -------------------------------------------------------------------------------------------------

    @Test
    void everyBatchIsSavedBeforeTheNextCallStarts() {
        List<Integer> rowsAtCallStart = new CopyOnWriteArrayList<>();
        behaviour = (call, level, kind, progress) -> {
            rowsAtCallStart.add(bank.total());
            if (call == 4) {
                return blockUntilInterrupted();
            }
            return clean(level, kind);
        };

        service.start(options(Seniority.JUNIOR, Seniority.MID, Seniority.SENIOR));
        waitUntil(() -> calls.get() == 4);

        assertThat(rowsAtCallStart.get(0)).isZero();
        assertThat(rowsAtCallStart.get(1)).isPositive();
        assertThat(rowsAtCallStart.get(2)).isGreaterThan(rowsAtCallStart.get(1));
        assertThat(rowsAtCallStart.get(3)).isGreaterThan(rowsAtCallStart.get(2));
        assertThat(bank.saveLog).hasSize(3);
        BankGenerationStatus status = service.status();
        assertThat(status.run().batches()).isEqualTo(3);
        assertThat(status.run().mcSaved() + status.run().codingSaved()).isEqualTo(bank.total());
        service.stop();
        waitForState(BankRunState.STOPPED);
    }

    @Test
    void theJobStopsAfterTheBatchThatReachesTheThreshold() {
        behaviour = (call, level, kind, progress) -> {
            if (call == 2) {
                observe(0.82);
            }
            return clean(level, kind);
        };

        service.start(options(Seniority.JUNIOR));
        waitForState(BankRunState.STOPPED);

        BankGenerationStatus status = service.status();
        assertThat(status.stopReason()).isEqualTo(BankStopReason.USAGE_THRESHOLD);
        assertThat(status.message()).contains("82%").contains("5-hour session").contains("limit 80%");
        assertThat(calls.get()).isEqualTo(2);
        assertThat(bank.saveLog).hasSize(2); // the batch that reached 82% was saved, then the job stopped
        assertThat(status.run().batches()).isEqualTo(2);
        assertThat(status.usage().blockingWindow()).isEqualTo("five_hour");
        assertThat(status.usage().highestPercent()).isEqualTo(82);
        assertThat(status.phase()).isNull();
    }

    @Test
    void belowTheThresholdItGoesOnAndAnExpiredReadingIsIgnored() {
        behaviour = (call, level, kind, progress) -> {
            if (call == 1) {
                observe(0.79);
            } else if (call == 2) {
                // the window was already over: nothing is known about it any more
                observe("five_hour", 0.99, NOW.minus(Duration.ofMinutes(1)), "allowed");
            } else if (call == 3) {
                observe(0.81);
            }
            return clean(level, kind);
        };

        service.start(options(Seniority.JUNIOR));
        waitForState(BankRunState.STOPPED);

        assertThat(service.status().stopReason()).isEqualTo(BankStopReason.USAGE_THRESHOLD);
        assertThat(calls.get()).isEqualTo(3);
    }

    @Test
    void theHardLimitCancelsTheRunningCallAndSavesNothingFromIt() {
        CountDownLatch inCall = new CountDownLatch(1);
        behaviour = (call, level, kind, progress) -> {
            inCall.countDown();
            return blockUntilInterrupted();
        };

        service.start(options(Seniority.MID));
        await(inCall);
        observe(0.96);
        waitForState(BankRunState.STOPPED);

        BankGenerationStatus status = service.status();
        assertThat(status.stopReason()).isEqualTo(BankStopReason.USAGE_LIMIT);
        assertThat(status.message()).contains("96%").contains("hard limit 95%");
        assertThat(calls.get()).isEqualTo(1);
        assertThat(bank.saveLog).isEmpty();
    }

    @Test
    void aRejectedWindowIsAlsoAHardStop() {
        CountDownLatch inCall = new CountDownLatch(1);
        behaviour = (call, level, kind, progress) -> {
            inCall.countDown();
            return blockUntilInterrupted();
        };

        service.start(options(Seniority.MID));
        await(inCall);
        observe("seven_day", 0.5, NOW.plus(Duration.ofDays(1)), "rejected");
        waitForState(BankRunState.STOPPED);

        assertThat(service.status().stopReason()).isEqualTo(BankStopReason.USAGE_LIMIT);
        assertThat(bank.saveLog).isEmpty();
    }

    @Test
    void aRejectedWindowThatIsNotWatchedDoesNotStopTheRun() {
        behaviour = (call, level, kind, progress) -> {
            if (call == 1) {
                observe("seven_day_opus", 0.2, NOW.plus(Duration.ofDays(1)), "rejected");
            }
            if (call == 3) {
                return blockUntilInterrupted();
            }
            return clean(level, kind);
        };

        service.start(options(Seniority.MID));
        waitUntil(() -> calls.get() == 3);

        assertThat(service.status().state()).isEqualTo(BankRunState.RUNNING);
        service.stop();
        waitForState(BankRunState.STOPPED);
        assertThat(service.status().stopReason()).isEqualTo(BankStopReason.USER);
    }

    @Test
    void startIsNotRefusedBecauseOfAnUnwatchedRejectedWindow() {
        observe("seven_day_opus", 0.2, NOW.plus(Duration.ofDays(1)), "rejected");
        observe(0.1);

        service.start(options(Seniority.MID));
        service.stop();
        waitForState(BankRunState.STOPPED);
    }

    @Test
    void tooManyBatchesThatAddNothingEndTheRun() {
        behaviour = (call, level, kind, progress) ->
                new GeneratedBatch(level, Kind.STORY, 3, List.of(), List.of(), false);

        service.start(options(Seniority.JUNIOR));
        waitForState(BankRunState.FAILED);

        BankGenerationStatus status = service.status();
        assertThat(status.stopReason()).isEqualTo(BankStopReason.TOO_MANY_FAILURES);
        assertThat(status.message()).isEqualTo("No question passed the checks in the last 10 batches");
        assertThat(calls.get()).isEqualTo(10);
        assertThat(sleeps).isEmpty();
    }

    @Test
    void aSavedQuestionResetsTheEmptyBatchCounter() {
        behaviour = (call, level, kind, progress) -> {
            if (call == 25) {
                return blockUntilInterrupted();
            }
            if (call % 9 == 0) {
                return clean(level, kind); // saves something after 8 empty batches
            }
            return new GeneratedBatch(level, Kind.STORY, 3, List.of(), List.of(), false);
        };

        service.start(options(Seniority.JUNIOR));
        waitUntil(() -> calls.get() == 25);

        assertThat(service.status().state()).isEqualTo(BankRunState.RUNNING);
        service.stop();
        waitForState(BankRunState.STOPPED);
    }

    @Test
    void anUnexpectedCrashOfTheJobHasItsOwnStopReason() {
        QuestionBank crashing = new QuestionBank(null, null, Clock.systemUTC(), "m") {
            @Override
            public BankCounts counts() {
                throw new Error("boom");
            }
        };
        BankGenerationService custom = new BankGenerationService(generator, crashing, usage, candidateJobs, grading,
                llmClient, clock, new BankGenerationService.Settings(true, 0.80, 0.95, 5, 10, Duration.ofSeconds(30),
                Duration.ofMinutes(5)), executor, sleeps::add, new Random(1));

        custom.start(options(Seniority.JUNIOR));
        waitUntil(() -> custom.status().state() == BankRunState.FAILED);

        assertThat(custom.status().stopReason()).isEqualTo(BankStopReason.INTERNAL_ERROR);
        assertThat(custom.status().message()).contains("unexpected error").doesNotContain("boom");
    }

    @Test
    void aBatchThatFinishesDespiteTheHardStopIsNotSaved() {
        CountDownLatch inCall = new CountDownLatch(1);
        CountDownLatch go = new CountDownLatch(1);
        behaviour = (call, level, kind, progress) -> {
            inCall.countDown();
            try {
                go.await();
            } catch (InterruptedException e) {
                // a generator that does not notice the interrupt and returns a batch anyway
                Thread.currentThread().interrupt();
            }
            return clean(level, kind);
        };

        service.start(options(Seniority.MID));
        await(inCall);
        observe(0.97);
        waitForState(BankRunState.STOPPED);

        assertThat(bank.saveLog).isEmpty();
        assertThat(service.status().stopReason()).isEqualTo(BankStopReason.USAGE_LIMIT);
    }

    @Test
    void theStopButtonInterruptsTheCallAndStartWorksAgain() {
        CountDownLatch inCall = new CountDownLatch(1);
        behaviour = (call, level, kind, progress) -> {
            if (call == 1) {
                inCall.countDown();
                return blockUntilInterrupted();
            }
            if (call == 2) {
                return blockUntilInterrupted();
            }
            return clean(level, kind);
        };

        service.start(options(Seniority.JUNIOR));
        await(inCall);
        assertThat(service.stop().state()).isEqualTo(BankRunState.STOPPING);
        assertThat(service.stop().state()).isIn(BankRunState.STOPPING, BankRunState.STOPPED); // twice is harmless
        waitForState(BankRunState.STOPPED);

        BankGenerationStatus stopped = service.status();
        assertThat(stopped.stopReason()).isEqualTo(BankStopReason.USER);
        assertThat(stopped.phase()).isNull();
        assertThat(stopped.finishedAt()).isNotNull();
        assertThat(calls.get()).isEqualTo(1);
        assertThat(bank.saveLog).isEmpty();
        assertThat(service.stop().state()).isEqualTo(BankRunState.STOPPED); // nothing runs: idempotent

        service.start(options(Seniority.JUNIOR));
        waitUntil(() -> calls.get() == 2);
        assertThat(service.status().state()).isEqualTo(BankRunState.RUNNING);
        service.stop();
        waitForState(BankRunState.STOPPED);
    }

    @Test
    void theInterruptDoesNotLeakIntoTheNextRun() {
        behaviour = (call, level, kind, progress) -> {
            if (call == 1 || call == 3) {
                return blockUntilInterrupted();
            }
            return clean(level, kind);
        };
        service.start(options(Seniority.JUNIOR));
        waitUntil(() -> calls.get() == 1);
        service.stop();
        waitForState(BankRunState.STOPPED);

        service.start(options(Seniority.JUNIOR));
        waitUntil(() -> calls.get() == 3); // call 2 completed normally on the same pool thread
        assertThat(service.status().run().batches()).isEqualTo(1);
        service.stop();
        waitForState(BankRunState.STOPPED);
    }

    @Test
    void theSameQuestionsTwiceAreCountedAsDuplicates() {
        behaviour = (call, level, kind, progress) -> {
            if (call == 3) {
                return blockUntilInterrupted();
            }
            // always the same three story questions, whatever kind the plan asked for
            return new GeneratedBatch(level, Kind.STORY, 3, List.of(question(Kind.STORY, "Same question one"),
                    question(Kind.STORY, "Same question two"), question(Kind.STORY, "Same question three")),
                    List.of(), false);
        };

        service.start(options(Seniority.JUNIOR));
        waitUntil(() -> calls.get() == 3);

        BankGenerationStatus status = service.status();
        assertThat(status.run().mcSaved()).isEqualTo(3);
        assertThat(status.run().duplicates()).isEqualTo(3);
        assertThat(bank.total()).isEqualTo(3);
        service.stop();
        waitForState(BankRunState.STOPPED);
    }

    @Test
    void rejectedQuestionsAreCounted() {
        behaviour = (call, level, kind, progress) -> {
            if (call == 2) {
                return blockUntilInterrupted();
            }
            // four written, one kept
            return new GeneratedBatch(level, Kind.CONCEPT, 4, List.of(question(Kind.CONCEPT, "Only good one")),
                    List.of(), false);
        };

        service.start(options(Seniority.JUNIOR));
        waitUntil(() -> calls.get() == 2);

        assertThat(service.status().run().mcRejected()).isEqualTo(3);
        assertThat(service.status().run().mcSaved()).isEqualTo(1);
        service.stop();
        waitForState(BankRunState.STOPPED);
    }

    @Test
    void candidateWorkGoesFirst() {
        for (AtomicInteger backlog : List.of(candidateBacklog, gradingBacklog)) {
            backlog.set(1);
            calls.set(0);
            behaviour = (call, level, kind, progress) -> {
                if (call == 2) {
                    return blockUntilInterrupted();
                }
                return clean(level, kind);
            };
            service.start(options(Seniority.JUNIOR));

            waitUntil(() -> service.status().phase() == BankPhase.WAITING_FOR_CANDIDATE);
            assertThat(calls.get()).isZero();
            assertThat(sleeps).contains(Duration.ofSeconds(2));

            backlog.set(0);
            waitUntil(() -> calls.get() == 2);
            service.stop();
            waitForState(BankRunState.STOPPED);
        }
    }

    @Test
    void itAlsoWaitsAtAStageBoundaryInsideABatchAndThenShowsTheStageAgain() {
        List<BankPhase> phases = new CopyOnWriteArrayList<>();
        behaviour = (call, level, kind, progress) -> {
            if (call == 2) {
                return blockUntilInterrupted();
            }
            progress.stage(GenerationStage.WRITING_QUESTIONS);
            phases.add(service.status().phase());
            progress.stage(GenerationStage.CHECKING_QUESTIONS);
            phases.add(service.status().phase());
            candidateBacklog.set(1); // a candidate arrives while the batch is being checked
            progress.stage(GenerationStage.REVIEWING);
            phases.add(service.status().phase());
            return clean(level, kind);
        };

        service.start(options(Seniority.JUNIOR));
        waitUntil(() -> service.status().phase() == BankPhase.WAITING_FOR_CANDIDATE);
        candidateBacklog.set(0);
        waitUntil(() -> calls.get() == 2);

        assertThat(phases).containsExactly(BankPhase.WRITING, BankPhase.CHECKING, BankPhase.REVIEWING);
        service.stop();
        waitForState(BankRunState.STOPPED);
    }

    @Test
    void aFailedBatchBacksOffAndASuccessResetsTheCounter() {
        behaviour = (call, level, kind, progress) -> {
            if (call == 1) {
                throw new LlmException("Claude took too long to answer.");
            }
            if (call == 3) {
                return blockUntilInterrupted();
            }
            return clean(level, kind);
        };

        service.start(options(Seniority.JUNIOR));
        waitUntil(() -> calls.get() == 3);

        BankGenerationStatus status = service.status();
        assertThat(sleeps).containsExactly(Duration.ofSeconds(30));
        assertThat(status.run().failedBatches()).isEqualTo(1);
        assertThat(status.run().consecutiveFailures()).isZero();
        assertThat(status.run().batches()).isEqualTo(1);
        assertThat(status.lastError().message()).isEqualTo("Claude took too long to answer.");
        service.stop();
        waitForState(BankRunState.STOPPED);
    }

    @Test
    void fiveFailuresInARowEndTheRunWithTheLastMessage() {
        behaviour = (call, level, kind, progress) -> {
            throw new LlmException("Claude is temporarily unavailable " + call + ".");
        };

        service.start(options(Seniority.JUNIOR));
        waitForState(BankRunState.FAILED);

        BankGenerationStatus status = service.status();
        assertThat(status.stopReason()).isEqualTo(BankStopReason.TOO_MANY_FAILURES);
        assertThat(status.message()).contains("5 failed batches in a row").contains("unavailable 5.");
        assertThat(calls.get()).isEqualTo(5);
        assertThat(sleeps).containsExactly(Duration.ofSeconds(30), Duration.ofSeconds(60), Duration.ofSeconds(120),
                Duration.ofSeconds(240));
        assertThat(status.run().failedBatches()).isEqualTo(5);
    }

    @Test
    void theBackoffIsCappedAtItsMaximum() {
        BankGenerationService custom = new BankGenerationService(generator, bank, usage, candidateJobs, grading,
                llmClient, clock, new BankGenerationService.Settings(true, 0.80, 0.95, 8, 10, Duration.ofSeconds(30),
                Duration.ofSeconds(100)), executor, sleeps::add, new Random(1));
        behaviour = (call, level, kind, progress) -> {
            throw new LlmException("down");
        };

        custom.start(options(Seniority.JUNIOR));
        waitUntil(() -> custom.status().state() == BankRunState.FAILED);

        assertThat(sleeps).startsWith(Duration.ofSeconds(30), Duration.ofSeconds(60), Duration.ofSeconds(100))
                .allMatch(d -> d.compareTo(Duration.ofSeconds(100)) <= 0);
    }

    @Test
    void aReviewThatDidNotCompleteCountsAsAFailure() {
        behaviour = (call, level, kind, progress) -> {
            if (call == 2) {
                return blockUntilInterrupted();
            }
            return new GeneratedBatch(level, Kind.STORY, 3, List.of(), List.of(), true);
        };

        service.start(options(Seniority.JUNIOR));
        waitUntil(() -> calls.get() == 2);

        assertThat(service.status().run().failedBatches()).isEqualTo(1);
        assertThat(service.status().lastError().message()).contains("review");
        assertThat(bank.saveLog).isEmpty();
        service.stop();
        waitForState(BankRunState.STOPPED);
    }

    @Test
    void aUsageLimitErrorStopsAtOnce() {
        behaviour = (call, level, kind, progress) -> {
            throw new LlmUsageLimitException("Your Claude usage limit has been reached. Try again after it resets.");
        };

        service.start(options(Seniority.JUNIOR));
        waitForState(BankRunState.STOPPED);

        assertThat(service.status().stopReason()).isEqualTo(BankStopReason.USAGE_LIMIT);
        assertThat(calls.get()).isEqualTo(1);
        assertThat(sleeps).isEmpty();
    }

    @Test
    void notBeingSignedInEndsTheRunAsFailedAtOnce() {
        behaviour = (call, level, kind, progress) -> {
            throw new LlmNotSignedInException("Claude is not signed in. Run `claude` once and sign in (/login).");
        };

        service.start(options(Seniority.JUNIOR));
        waitForState(BankRunState.FAILED);

        BankGenerationStatus status = service.status();
        assertThat(status.stopReason()).isEqualTo(BankStopReason.LLM_UNAVAILABLE);
        assertThat(status.message()).contains("not signed in");
        assertThat(calls.get()).isEqualTo(1);
    }

    @Test
    void anUnexpectedErrorCountsAsAFailureWithAGenericMessage() {
        behaviour = (call, level, kind, progress) -> {
            if (call == 2) {
                return blockUntilInterrupted();
            }
            throw new IllegalArgumentException("secret detail");
        };

        service.start(options(Seniority.JUNIOR));
        waitUntil(() -> calls.get() == 2);

        assertThat(service.status().lastError().message()).doesNotContain("secret").contains("unexpectedly");
        service.stop();
        waitForState(BankRunState.STOPPED);
    }

    @Test
    void theRunCompletesWhenTheTargetsAreReached() {
        service.start(new BankRunOptions(List.of(Seniority.JUNIOR), 3, 2, true));
        waitForState(BankRunState.COMPLETED);

        BankGenerationStatus status = service.status();
        assertThat(status.stopReason()).isEqualTo(BankStopReason.TARGET_REACHED);
        assertThat(status.run().mcSaved()).isGreaterThanOrEqualTo(3);
        assertThat(status.run().codingSaved()).isEqualTo(2);
        assertThat(status.options().targetMcPerLevel()).isEqualTo(3);
        assertThat(status.phase()).isNull();
    }

    @Test
    void aLevelAlreadyAtItsTargetIsSkipped() {
        bank.preload(Seniority.JUNIOR, 4, 3, 3, 2);
        List<Seniority> levels = new CopyOnWriteArrayList<>();
        behaviour = (call, level, kind, progress) -> {
            levels.add(level);
            return clean(level, kind);
        };

        service.start(new BankRunOptions(List.of(Seniority.JUNIOR, Seniority.MID), 10, 2, true));
        waitForState(BankRunState.COMPLETED);

        assertThat(levels).isNotEmpty().containsOnly(Seniority.MID);
    }

    @Test
    void startIsRefusedWhileRunning() {
        behaviour = (call, level, kind, progress) -> blockUntilInterrupted();
        service.start(options(Seniority.JUNIOR));

        assertRefused(() -> service.start(options(Seniority.MID)), 409, "ALREADY_RUNNING");
        service.stop();
        waitForState(BankRunState.STOPPED);
    }

    @Test
    void startIsRefusedWhenTheReviewIsOff() {
        when(generator.isReviewEnabled()).thenReturn(false);

        assertRefused(() -> service.start(options(Seniority.JUNIOR)), 409, "REVIEW_DISABLED");
        assertThat(service.status().state()).isEqualTo(BankRunState.IDLE);
    }

    @Test
    void startIsRefusedWhenUsageIsAlreadyOverTheThresholdAndSaysWhenItResets() {
        Instant resets = NOW.plus(Duration.ofHours(2));
        observe("five_hour", 0.83, resets, "allowed_warning");

        assertThatThrownBy(() -> service.start(options(Seniority.JUNIOR))).isInstanceOfSatisfying(
                BankStartException.class, e -> {
                    assertThat(e.status()).isEqualTo(409);
                    assertThat(e.code()).isEqualTo("USAGE_THRESHOLD");
                    assertThat(e.getMessage()).contains("83%").contains("limit 80%");
                    assertThat(e.resetsAt()).isEqualTo(resets.toEpochMilli());
                });
        assertThat(calls.get()).isZero();
    }

    @Test
    void anExpiredReadingDoesNotRefuseStart() {
        observe("five_hour", 0.9, NOW.plus(Duration.ofMinutes(5)), "allowed");
        clock.now = NOW.plus(Duration.ofMinutes(6));

        service.start(options(Seniority.JUNIOR));
        waitUntil(() -> calls.get() >= 1);
        service.stop();
        waitForState(BankRunState.STOPPED);
    }

    @Test
    void withoutAGaugeStartNeedsAnAcknowledgement() {
        BankRunOptions unconfirmed = new BankRunOptions(List.of(Seniority.JUNIOR), null, null, false);

        assertRefused(() -> service.start(unconfirmed), 409, "NO_GAUGE");

        // with a gauge there is nothing to confirm
        observe(0.1);
        service.start(unconfirmed);
        service.stop();
        waitForState(BankRunState.STOPPED);
    }

    @Test
    void startIsRefusedWhenSwitchedOff() {
        service = build(false);

        assertRefused(() -> service.start(options(Seniority.JUNIOR)), 403, "DISABLED");
    }

    @Test
    void badInputIsRefusedWith400() {
        assertRefused(() -> service.start(new BankRunOptions(List.of(), null, null, true)), 400, "NO_LEVEL");
        assertRefused(() -> service.start(new BankRunOptions(null, null, null, true)), 400, "NO_LEVEL");
        assertRefused(() -> service.start(new BankRunOptions(List.of(Seniority.MID), 0, null, true)), 400,
                "BAD_TARGET");
        assertRefused(() -> service.start(new BankRunOptions(List.of(Seniority.MID), null, 10_001, true)), 400,
                "BAD_TARGET");
        assertThat(service.status().state()).isEqualTo(BankRunState.IDLE);
    }

    @Test
    void aMissingClaudeCommandIsAnLlmException() {
        doThrow(new LlmException("The claude command was not found.")).when(llmClient).checkAvailable();

        assertThatThrownBy(() -> service.start(options(Seniority.JUNIOR))).isInstanceOf(LlmException.class)
                .hasMessageContaining("not found");
        assertThat(service.status().state()).isEqualTo(BankRunState.IDLE);
    }

    @Test
    void theIdleStatusHasTheGaugeAndNothingElse() {
        JsonNode json = mapper.valueToTree(service.status());

        assertThat(json.path("state").asString()).isEqualTo("IDLE");
        for (String field : List.of("phase", "stopReason", "message", "options", "startedAt", "finishedAt", "current",
                "run", "lastError")) {
            assertThat(json.path(field).isNull()).as(field).isTrue();
        }
        assertThat(json.path("serverNow").asLong()).isEqualTo(NOW.toEpochMilli());
        assertThat(json.path("usage").path("source").asString()).isEqualTo("NONE");
        assertThat(json.path("usage").path("highestPercent").isNull()).isTrue();
        assertThat(json.path("usage").path("windows")).isEmpty();
        assertThat(json.path("usage").path("thresholdPercent").asInt()).isEqualTo(80);
    }

    @Test
    void theRunningStatusFollowsTheContract() {
        observe(0.63);
        behaviour = (call, level, kind, progress) -> {
            progress.stage(GenerationStage.REVIEWING);
            return blockUntilInterrupted();
        };

        service.start(new BankRunOptions(List.of(Seniority.JUNIOR, Seniority.MID), null, 5, false));
        waitUntil(() -> service.status().phase() == BankPhase.REVIEWING);

        JsonNode json = mapper.valueToTree(service.status());
        assertThat(json.path("state").asString()).isEqualTo("RUNNING");
        assertThat(json.path("phase").asString()).isEqualTo("REVIEWING");
        assertThat(json.path("stopReason").isNull()).isTrue();
        assertThat(json.path("options").path("levels").get(0).asString()).isEqualTo("junior");
        assertThat(json.path("options").path("targetMcPerLevel").isNull()).isTrue();
        assertThat(json.path("options").path("targetCodingPerLevel").asInt()).isEqualTo(5);
        assertThat(json.path("startedAt").asLong()).isEqualTo(NOW.toEpochMilli());
        assertThat(json.path("finishedAt").isNull()).isTrue();
        assertThat(json.path("current").path("level").asString()).isIn("junior", "mid");
        assertThat(json.path("current").path("levelLabel").asString()).isIn("Junior", "Mid-Level");
        assertThat(json.path("current").path("kind").asString()).isIn("STORY", "CODE", "CONCEPT", "CODING");
        for (String field : List.of("batches", "failedBatches", "mcSaved", "codingSaved", "mcRejected",
                "codingRejected", "duplicates", "consecutiveFailures")) {
            assertThat(json.path("run").path(field).isNumber()).as(field).isTrue();
        }
        JsonNode gauge = json.path("usage");
        assertThat(gauge.path("source").asString()).isEqualTo("CLI");
        assertThat(gauge.path("highestPercent").asInt()).isEqualTo(63);
        assertThat(gauge.path("blockingWindow").isNull()).as("null below the threshold").isTrue();
        assertThat(gauge.path("windows").get(0).path("window").asString()).isEqualTo("five_hour");
        assertThat(gauge.path("windows").get(0).path("label").asString()).isEqualTo("5-hour session");
        assertThat(gauge.path("windows").get(0).path("usedPercent").asInt()).isEqualTo(63);
        assertThat(gauge.path("windows").get(0).path("resetsAt").asLong())
                .isEqualTo(NOW.plus(Duration.ofHours(2)).toEpochMilli());
        service.stop();
        waitForState(BankRunState.STOPPED);
    }
}
