package interviewer.inw.assessment;

import interviewer.inw.assessment.AssessmentGenerator.LlmCodeQuestion;
import interviewer.inw.assessment.AssessmentGenerator.LlmCodeReview;
import interviewer.inw.assessment.AssessmentGenerator.LlmConceptQuestion;
import interviewer.inw.assessment.AssessmentGenerator.LlmDesign;
import interviewer.inw.assessment.AssessmentGenerator.LlmReviewIssue;
import interviewer.inw.assessment.AssessmentGenerator.LlmRubricItem;
import interviewer.inw.assessment.AssessmentGenerator.LlmMultipleChoiceSet;
import interviewer.inw.assessment.AssessmentGenerator.LlmStory;
import interviewer.inw.assessment.AssessmentGenerator.LlmStoryQuestion;
import interviewer.inw.assessment.AssessmentGenerator.LlmWrongAnswer;
import interviewer.inw.assessment.GeneratedAssessment.MultipleChoiceQuestion;
import interviewer.inw.assessment.QuestionReviewer.LlmReview;
import interviewer.inw.assessment.QuestionReviewer.LlmReviews;
import interviewer.inw.assessment.QuestionReviewerTest.FakeLlm;
import interviewer.inw.grading.CodeRunner;
import interviewer.inw.llm.LlmClient;
import interviewer.inw.llm.LlmException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The whole generation with a fake model: five parallel writing calls, then the review and the rewrites. */
class AssessmentGeneratorFlowTest {

    /** Questions the fake reviewer flags as ambiguous, by question text ("S1?", "C2?", "K1?", ...). */
    private final Set<String> flagged = new HashSet<>();
    /** What the first multiple-choice call returns; tests may break questions in it. */
    private final List<LlmStoryQuestion> stories = new ArrayList<>(IntStream.rangeClosed(1, 3)
            .mapToObj(i -> story("S" + i, "correct S" + i)).toList());
    private final List<LlmCodeQuestion> code = new ArrayList<>(IntStream.rangeClosed(1, 3)
            .mapToObj(i -> code("C" + i, "correct C" + i)).toList());
    private final List<LlmConceptQuestion> concepts = new ArrayList<>(IntStream.rangeClosed(1, 4)
            .mapToObj(i -> concept("K" + i, "correct K" + i)).toList());
    /** How the fake writes a rewritten question; tests may make it break the rules. */
    private Function<String, String[]> rewrittenAnswers = id -> new String[] {"correct " + id, "x", "y", "z"};
    private boolean reviewFails;
    private boolean rewriteFails;
    /** Runs when the fake receives the rewrite or review call, before it answers. */
    private Runnable onRewrite;
    private Runnable onReview;
    /** The key of questions whose key is not "correct <id>", for the fake reviewer. */
    private final Map<String, String> correctAnswers = new HashMap<>();

    /**
     * Runs inside each of the five first calls ("multiple_choice_stories", ..., "code_review_question",
     * "design_question"), before it answers.
     */
    private volatile Consumer<String> onFirstCall;

    private final FakeLlm llm = new FakeLlm(this::answer);

    private static final String ORDER = "C1?,S1?,K1?,S2?,C2?,S3?,K2?,C3?,K3?,K4?";

    @Test
    void theMultipleChoiceReviewAndDesignQuestionsAreWrittenInSeparateFocusedCalls() {
        QuestionPlan plan = QuestionPlan.random(Seniority.JUNIOR, new Random(7));

        GeneratedAssessment assessment = generator(true).generate(Seniority.JUNIOR, plan);

        assertThat(schemaNames().subList(0, 5)).containsExactlyInAnyOrder("multiple_choice_stories",
                "multiple_choice_code", "multiple_choice_concepts", "code_review_question", "design_question");
        assertThat(schemaNamesAfterWriting()).containsExactly("review");

        LlmClient.Prompt stories = promptNamed("multiple_choice_stories");
        LlmClient.Prompt code = promptNamed("multiple_choice_code");
        LlmClient.Prompt concepts = promptNamed("multiple_choice_concepts");
        assertThat(stories.user()).contains("storyQuestions: exactly 3", "Storytelling", "mistake", "answerFormat")
                .doesNotContain("codeQuestions:").doesNotContain("conceptQuestions:").doesNotContain("LeetCode")
                .doesNotContain("Code review:").doesNotContain("planted");
        assertThat(code.user()).contains("codeQuestions: exactly 3", "mistake", "answerFormat")
                .doesNotContain("storyQuestions:").doesNotContain("conceptQuestions:").doesNotContain("Storytelling");
        assertThat(concepts.user()).contains("conceptQuestions: exactly 4", "mistake", "answerFormat")
                .doesNotContain("storyQuestions:").doesNotContain("codeQuestions:").doesNotContain("Storytelling");
        // Each call sees only the plan lines of its own group, numbered from 1.
        assertThat(stories.user()).contains(plan.describeMultipleChoice(List.of(0, 1, 2), List.of(), List.of()))
                .doesNotContain("codeQuestions, in this order").doesNotContain("conceptQuestions, in this order");
        assertThat(code.user()).contains(plan.describeMultipleChoice(List.of(), List.of(0, 1, 2), List.of()))
                .doesNotContain("storyQuestions, in this order").doesNotContain("conceptQuestions, in this order");
        assertThat(concepts.user()).contains(plan.describeMultipleChoice(List.of(), List.of(), List.of(0, 1, 2, 3)))
                .doesNotContain("storyQuestions, in this order").doesNotContain("codeQuestions, in this order");
        // One group in each schema, with exactly its number of questions.
        assertThat(groupSizes(stories)).containsExactly(Map.entry("storyQuestions", 3));
        assertThat(groupSizes(code)).containsExactly(Map.entry("codeQuestions", 3));
        assertThat(groupSizes(concepts)).containsExactly(Map.entry("conceptQuestions", 4));
        assertThat(stories.maxTokens()).isEqualTo(AssessmentGenerator.groupTokens(AssessmentGenerator.Group.STORY, 3))
                .isGreaterThan(code.maxTokens()).isLessThan(16000);
        assertThat(code.maxTokens()).isEqualTo(AssessmentGenerator.groupTokens(AssessmentGenerator.Group.CODE, 3))
                .isGreaterThan(concepts.maxTokens());
        assertThat(concepts.maxTokens())
                .isEqualTo(AssessmentGenerator.groupTokens(AssessmentGenerator.Group.CONCEPT, 4));
        LlmClient.Prompt review = promptNamed("code_review_question");
        assertThat(review.user()).contains(plan.codeReview().describe(), Seniority.JUNIOR.codeReviewGuidance())
                .doesNotContain("storyQuestions").doesNotContain("Storytelling");
        assertThat(review.maxTokens()).isEqualTo(AssessmentGenerator.MAX_CODE_REVIEW_TOKENS);
        LlmClient.Prompt design = promptNamed("design_question");
        assertThat(design.user()).contains(plan.design().describe(), Seniority.JUNIOR.designGuidance())
                .doesNotContain("storyQuestions");
        assertThat(String.join(",", assessment.multipleChoiceQuestions().stream()
                .map(MultipleChoiceQuestion::question).toList())).isEqualTo(ORDER);
        assertThat(assessment.codeReview().issues()).hasSize(2);
        assertThat(assessment.design().rubric()).hasSize(5);
    }

    @Test
    void theFiveFirstCallsOverlap() {
        CountDownLatch all = new CountDownLatch(5);
        AtomicInteger inFlight = new AtomicInteger();
        AtomicInteger maxInFlight = new AtomicInteger();
        onFirstCall = name -> {
            maxInFlight.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
            all.countDown();
            try {
                // A serial implementation never gets all five in flight and fails here.
                await(all);
            } finally {
                inFlight.decrementAndGet();
            }
        };

        GeneratedAssessment assessment = generator(false).generate(Seniority.MID);

        assertThat(maxInFlight.get()).isEqualTo(5);
        assertThat(assessment.multipleChoiceQuestions()).hasSize(10);
    }

    @Test
    void theOrderDoesNotDependOnWhichGroupFinishesFirst() {
        CountDownLatch conceptsDone = new CountDownLatch(1);
        CountDownLatch codeDone = new CountDownLatch(1);
        onFirstCall = name -> {
            switch (name) {
                case "multiple_choice_concepts" -> conceptsDone.countDown();
                case "multiple_choice_code" -> {
                    await(conceptsDone);
                    codeDone.countDown();
                }
                case "multiple_choice_stories" -> await(codeDone);
                default -> {
                }
            }
        };

        GeneratedAssessment assessment = generator(false).generate(Seniority.MID);

        assertThat(String.join(",", assessment.multipleChoiceQuestions().stream()
                .map(MultipleChoiceQuestion::question).toList())).isEqualTo(ORDER);
    }

    @Test
    void aCancelWhileTheCallsRunInterruptsAllOfThem() throws Exception {
        CountDownLatch started = new CountDownLatch(5);
        CountDownLatch interrupted = new CountDownLatch(5);
        onFirstCall = name -> {
            started.countDown();
            blockUntilInterrupted(interrupted);
        };
        AssessmentGenerator generator = generator(true);
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        Thread job = new Thread(() -> {
            try {
                generator.generate(Seniority.MID);
            } catch (Throwable e) {
                thrown.set(e);
            }
        });
        job.start();
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();

        job.interrupt();
        job.join(5000);

        assertThat(thrown.get()).isInstanceOf(GenerationCancelledException.class);
        assertThat(interrupted.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(schemaNames()).doesNotContain("review");
    }

    @Test
    void aJobCancelThroughTheProgressCallbackStopsEverything() throws Exception {
        CountDownLatch reviewStarted = new CountDownLatch(1);
        CountDownLatch reviewInterrupted = new CountDownLatch(1);
        onFirstCall = name -> {
            if (name.equals("code_review_question")) {
                reviewStarted.countDown();
                blockUntilInterrupted(reviewInterrupted);
            } else {
                await(reviewStarted);
            }
        };
        GenerationProgress cancelAtChecks = stage -> {
            if (stage == GenerationStage.CHECKING_QUESTIONS) {
                throw new GenerationCancelledException();
            }
        };

        assertThatThrownBy(() -> generator(true).generate(Seniority.MID, cancelAtChecks))
                .isInstanceOf(GenerationCancelledException.class);

        assertThat(reviewInterrupted.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(schemaNames()).doesNotContain("review");
    }

    @Test
    void aFailingGroupCancelsTheOthersAndKeepsItsMessage() throws Exception {
        CountDownLatch othersStarted = new CountDownLatch(4);
        CountDownLatch interrupted = new CountDownLatch(4);
        onFirstCall = name -> {
            if (name.equals("multiple_choice_concepts")) {
                await(othersStarted);
                throw new LlmException("The model's answer was cut off. Please try again.");
            }
            othersStarted.countDown();
            blockUntilInterrupted(interrupted);
        };

        assertThatThrownBy(() -> generator(true).generate(Seniority.MID)).isInstanceOf(LlmException.class)
                .hasMessage("The model's answer was cut off. Please try again.");

        assertThat(interrupted.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(schemaNames()).doesNotContain("review");
    }

    @Test
    void aFailingCodeReviewCallEndsTheWaitForTheQuestions() throws Exception {
        CountDownLatch questionCallsStarted = new CountDownLatch(4);
        CountDownLatch interrupted = new CountDownLatch(4);
        onFirstCall = name -> {
            if (name.equals("code_review_question")) {
                await(questionCallsStarted);
                throw new LlmException("The review went wrong.");
            }
            questionCallsStarted.countDown();
            blockUntilInterrupted(interrupted);
        };

        assertThatThrownBy(() -> generator(true).generate(Seniority.MID)).isInstanceOf(LlmException.class)
                .hasMessage("The review went wrong.");

        assertThat(interrupted.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(schemaNames()).doesNotContain("review");
    }

    @Test
    void aDesignFailureAfterTheQuestionsAreWrittenIsNoticedAtTheNextStage() throws Exception {
        flagged.add("S1?");
        CountDownLatch releaseDesign = new CountDownLatch(1);
        CountDownLatch designDone = new CountDownLatch(1);
        onFirstCall = name -> {
            if (name.equals("design_question")) {
                await(releaseDesign);
                throw new LlmException("The design went wrong.");
            }
        };
        // afterExecute runs when the design part has completely finished, failure recorded included.
        ExecutorService pool = new ThreadPoolExecutor(0, Integer.MAX_VALUE, 60, TimeUnit.SECONDS,
                new SynchronousQueue<>()) {
            @Override
            protected void afterExecute(Runnable r, Throwable t) {
                if (r instanceof GenerationParts.Part<?> part && part.name().equals("design")) {
                    designDone.countDown();
                }
            }
        };
        onReview = () -> {
            releaseDesign.countDown();
            await(designDone);
        };
        llm.prompts.clear();
        AssessmentGenerator generator = new AssessmentGenerator(llm, new CodeRunner(), true, pool);

        try {
            assertThatThrownBy(() -> generator.generate(Seniority.MID)).isInstanceOf(LlmException.class)
                    .hasMessage("The design went wrong.");
        } finally {
            pool.shutdownNow();
        }

        assertThat(schemaNames()).doesNotContain("multiple_choice");
    }

    @Test
    void stagesAreReportedOnlyFromTheCallingThread() {
        flagged.add("S2?");
        List<GenerationStage> stages = new ArrayList<>();
        Set<Thread> threads = new HashSet<>();

        generator(true).generate(Seniority.MID, stage -> {
            stages.add(stage);
            threads.add(Thread.currentThread());
        });

        assertThat(threads).containsExactly(Thread.currentThread());
        assertThat(stages).containsExactly(GenerationStage.values());
    }

    @Test
    void aSlowCodeReviewCallIsWaitedForAfterTheQuestions() {
        CountDownLatch releaseReview = new CountDownLatch(1);
        onFirstCall = name -> {
            if (name.equals("code_review_question")) {
                await(releaseReview);
            }
        };
        List<GenerationStage> stages = new ArrayList<>();

        GeneratedAssessment assessment = generator(false).generate(Seniority.MID, stage -> {
            stages.add(stage);
            if (stage == GenerationStage.WRITING_OPEN_QUESTIONS) {
                // The questions are done and the review call is still blocked: release it from another thread.
                new Thread(releaseReview::countDown).start();
            }
        });

        assertThat(assessment.codeReview()).isNotNull();
        assertThat(stages).containsExactly(GenerationStage.WRITING_QUESTIONS, GenerationStage.CHECKING_QUESTIONS,
                GenerationStage.WRITING_OPEN_QUESTIONS);
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new AssertionError("the calls did not run at the same time");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LlmException("The request to the model was interrupted.");
        }
    }

    /** Stands in for a model call that the cancel kills: records the interrupt, then fails like the real client. */
    private static void blockUntilInterrupted(CountDownLatch interrupted) {
        try {
            new CountDownLatch(1).await(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            interrupted.countDown();
            Thread.currentThread().interrupt();
            throw new LlmException("The request to the model was interrupted.");
        }
    }

    private List<String> schemaNames() {
        return llm.prompts.stream().map(LlmClient.Prompt::schemaName).toList();
    }

    /** The calls after the five parallel first ones (whose order is not fixed). */
    private List<String> schemaNamesAfterWriting() {
        return schemaNames().subList(5, schemaNames().size());
    }

    private LlmClient.Prompt promptNamed(String schemaName) {
        return llm.prompts.stream().filter(p -> p.schemaName().equals(schemaName)).findFirst().orElseThrow();
    }

    /** The prompt of the rewrite call, the only one named like this. */
    private LlmClient.Prompt rewritePrompt() {
        return promptNamed("multiple_choice");
    }

    @Test
    void questionsTheReviewFlagsAreRewrittenInTheirPlace() {
        flagged.addAll(List.of("S2?", "K1?"));

        GeneratedAssessment assessment = generator(true).generate(Seniority.MID);

        assertThat(schemaNamesAfterWriting())
                .containsExactly("review", "multiple_choice");
        LlmClient.Prompt rewrite = rewritePrompt();
        assertThat(groupSizes(rewrite)).containsExactly(Map.entry("storyQuestions", 1),
                Map.entry("conceptQuestions", 1));
        assertThat(rewrite.user()).contains("storyQuestions 1 (earlier version: \"S2?\"): more than one answer "
                + "can be defended as correct").contains("conceptQuestions 1 (earlier version: \"K1?\")");
        assertThat(assessment.multipleChoiceQuestions()).extracting(MultipleChoiceQuestion::question)
                .containsExactly("C1?", "S1?", "new-conceptQuestions-1?", "new-storyQuestions-1?", "C2?", "S3?",
                        "K2?", "C3?", "K3?", "K4?");
    }

    @Test
    void aQuestionThatBreaksARuleIsRewrittenEvenWithoutTheReview() {
        concepts.set(1, concept("K2", "correct K2", "All of the above"));

        GeneratedAssessment assessment = generator(false).generate(Seniority.SENIOR);

        assertThat(schemaNamesAfterWriting())
                .containsExactly("multiple_choice");
        assertThat(rewritePrompt().user()).contains("catch-all");
        assertThat(assessment.multipleChoiceQuestions()).extracting(MultipleChoiceQuestion::question)
                .contains("new-conceptQuestions-1?").doesNotContain("K2?");
    }

    @Test
    void aFieldFarOverTheLengthLimitIsRewrittenLikeAnyBrokenQuestion() {
        concepts.set(1, concept("K2", "x".repeat(AssessmentSchema.MAX_SHORT * 2), "a", "b", "c"));

        GeneratedAssessment assessment = generator(false).generate(Seniority.SENIOR);

        assertThat(rewritePrompt().user()).contains("far too long");
        assertThat(assessment.multipleChoiceQuestions()).extracting(MultipleChoiceQuestion::question)
                .contains("new-conceptQuestions-1?").doesNotContain("K2?");
    }

    @Test
    void aRewriteThatBreaksTheRulesKeepsAFlaggedQuestionButFailsABrokenOne() {
        flagged.add("S1?");
        rewrittenAnswers = id -> new String[] {"same", "same", "y", "z"};

        GeneratedAssessment assessment = generator(true).generate(Seniority.MID);
        assertThat(assessment.multipleChoiceQuestions()).extracting(MultipleChoiceQuestion::question)
                .contains("S1?");

        flagged.clear();
        code.set(0, code("C1", "correct C1", "correct C1"));
        assertThatThrownBy(() -> generator(true).generate(Seniority.MID))
                .isInstanceOf(AssessmentGenerationException.class);
    }

    @Test
    void aQuestionThatAsksWhatIsWrongAgainstItsKindIsRewrittenButNeverFailsTheAssessment() {
        code.set(1, new LlmCodeQuestion("Java Language", "trace a value", "int x = 1;\nSystem.out.println(x);",
                "What is wrong with C2?", "a value", "Because.", "correct C2", wrong("C2", "correct C2")));

        GeneratedAssessment assessment = generator(false).generate(Seniority.MID);
        assertThat(schemaNamesAfterWriting())
                .containsExactly("multiple_choice");
        assertThat(rewritePrompt().user()).contains("codeQuestions 1 (earlier version: \"What is wrong with C2?\"): "
                + "it asks what is wrong, but it is a \"trace a value\" question");
        assertThat(assessment.multipleChoiceQuestions()).extracting(MultipleChoiceQuestion::question)
                .contains("new-codeQuestions-1?").doesNotContain("What is wrong with C2?");

        rewriteFails = true;
        assertThat(generator(false).generate(Seniority.MID).multipleChoiceQuestions())
                .extracting(MultipleChoiceQuestion::question).contains("What is wrong with C2?");
    }

    @Test
    void aQuestionWhoseWrongAnswersAreAboutSomethingElseIsRewritten() {
        concepts.set(2, new LlmConceptQuestion("Collections", "core fact",
                "Which Map implementation keeps its keys in insertion order?", "a Map implementation", "Because.",
                "LinkedHashMap keeps insertion order", List.of(
                        new LlmWrongAnswer("m", "Add a database index"),
                        new LlmWrongAnswer("m", "Increase the heap size"),
                        new LlmWrongAnswer("m", "TreeMap sorts the keys"))));

        GeneratedAssessment assessment = generator(false).generate(Seniority.MID);

        assertThat(rewritePrompt().user()).contains("conceptQuestions 1 (earlier version: \"Which Map "
                + "implementation keeps its keys in insertion order?\"): these wrong answers are about something "
                + "other than the question", "\"Add a database index\", \"Increase the heap size\"");
        assertThat(assessment.multipleChoiceQuestions()).extracting(MultipleChoiceQuestion::question)
                .contains("new-conceptQuestions-1?");
    }

    @Test
    void realCompanyNamesTheModelStillWritesAreReplacedEverywhere() {
        stories.set(0, new LlmStoryQuestion("Concurrency", "next step",
                new LlmStory("You work at Spotify.", "Spotify's playlist sync broke.", "Details."),
                "class SpotifySync {}", "What should you check first at Spotify?", "an action", "Because.",
                "correct S1", wrong("S1", "correct S1")));

        GeneratedAssessment assessment = generator(false).generate(Seniority.MID);

        MultipleChoiceQuestion story = assessment.multipleChoiceQuestions().get(1);
        String invented = RealNames.replace("Spotify");
        assertThat(story.question()).isEqualTo("What should you check first at " + invented + "?");
        assertThat(story.scenario()).contains("You work at " + invented + ".").doesNotContain("Spotify");
        assertThat(story.code()).isEqualTo("class " + invented + "Sync {}");
        assertThat(story.options().get(story.correctOptionIndex())).isEqualTo("correct S1");
    }

    @Test
    void atMostFourQuestionsAreRewritten() {
        flagged.addAll(List.of("S1?", "S2?", "S3?", "C1?", "C2?", "C3?", "K1?", "K2?", "K3?", "K4?"));

        generator(true).generate(Seniority.MID);

        assertThat(groupSizes(rewritePrompt())).containsExactly(Map.entry("storyQuestions", 3),
                Map.entry("codeQuestions", 1));
    }

    @Test
    void aFailedReviewOrRewriteKeepsTheQuestions() {
        reviewFails = true;
        GeneratedAssessment unreviewed = generator(true).generate(Seniority.MID);
        assertThat(schemaNamesAfterWriting())
                .containsExactly("review");
        assertThat(unreviewed.multipleChoiceQuestions()).hasSize(10);

        reviewFails = false;
        rewriteFails = true;
        flagged.add("C2?");
        GeneratedAssessment kept = generator(true).generate(Seniority.MID);
        assertThat(kept.multipleChoiceQuestions()).extracting(MultipleChoiceQuestion::question)
                .contains("C2?");
    }

    @Test
    void correctSnippetsCostNoExtraModelCall() {
        code.set(0, snippetQuestion("C1", "System.out.println(1 + 2);", "3", "12", "4", "5"));

        GeneratedAssessment assessment = generator(true).generate(Seniority.MID, runnablePlan(Seniority.MID));

        assertThat(schemaNamesAfterWriting())
                .containsExactly("review");
        MultipleChoiceQuestion c1 = assessment.multipleChoiceQuestions().getFirst();
        assertThat(c1.options().get(c1.correctOptionIndex())).isEqualTo("3");
    }

    @Test
    void aCodeQuestionWithAWrongKeyIsRewrittenFirstAndTheCorrectedVersionIsUsed() {
        code.set(0, snippetQuestion("C1", "System.out.println(1 + 2);", "4", "3", "12", "5"));
        flagged.addAll(List.of("S1?", "S2?", "S3?", "K1?"));
        // The rewritten snippet prints 1, and so does its key.
        rewrittenAnswers = id -> new String[] {"1", "2", "3", "4"};

        GeneratedAssessment assessment = generator(true).generate(Seniority.MID, runnablePlan(Seniority.MID));

        LlmClient.Prompt rewrite = rewritePrompt();
        // Rule problems and mismatches come before review flags, so the code question is among the 4 rewrites.
        assertThat(groupSizes(rewrite)).containsEntry("codeQuestions", 1);
        assertThat(rewrite.user()).contains("codeQuestions 1 (earlier version: \"C1?\"): the correct answer is "
                + "wrong: running this code prints \"3\"");
        MultipleChoiceQuestion c1 = assessment.multipleChoiceQuestions().getFirst();
        assertThat(c1.question()).isEqualTo("new-codeQuestions-1?");
        assertThat(c1.options().get(c1.correctOptionIndex())).isEqualTo("1");
    }

    @Test
    void aKeyThatStaysWrongIsSwappedForTheAnswerTheRunProves() {
        code.set(0, snippetQuestion("C1", "System.out.println(1 + 2);", "4", "3", "12", "5"));
        // The rewrite is wrong again (it prints 1, its key says 2), so it is not used.
        rewrittenAnswers = id -> new String[] {"2", "1", "3", "4"};

        GeneratedAssessment assessment = generator(false).generate(Seniority.MID, runnablePlan(Seniority.MID));

        assertThat(schemaNamesAfterWriting())
                .containsExactly("multiple_choice");
        MultipleChoiceQuestion c1 = assessment.multipleChoiceQuestions().getFirst();
        assertThat(c1.question()).isEqualTo("C1?");
        assertThat(c1.options()).containsExactlyInAnyOrder("3", "4", "12", "5");
        assertThat(c1.options().get(c1.correctOptionIndex())).isEqualTo("3");
        assertThat(c1.explanation()).isEqualTo("Running this code prints: 3.");
    }

    @Test
    void aKeyThatStaysWrongWithoutAMatchingWrongAnswerFailsTheAssessment() {
        code.set(0, snippetQuestion("C1", "int a = 0;\nSystem.out.println(10 / a);", "0", "10", "Infinity", "NaN"));
        rewrittenAnswers = id -> new String[] {"2", "1", "3", "4"};

        assertThatThrownBy(() -> generator(false).generate(Seniority.MID, runnablePlan(Seniority.MID)))
                .isInstanceOf(AssessmentGenerationException.class)
                .hasMessage("The model returned a question with a wrong answer. Please try again.");
        assertThat(rewritePrompt().user())
                .contains("the correct answer is wrong: this code throws ArithmeticException");
    }

    @Test
    void theSnippetCheckRunsWithoutTheReview() {
        code.set(2, snippetQuestion("C3", "System.out.println(\"a\" + 1 + 2);", "a3", "a12", "3a", "12a"));
        rewrittenAnswers = id -> new String[] {"1", "2", "3", "4"};

        GeneratedAssessment assessment = generator(false).generate(Seniority.SENIOR, runnablePlan(Seniority.SENIOR));

        assertThat(schemaNamesAfterWriting())
                .containsExactly("multiple_choice");
        assertThat(rewritePrompt().user()).contains("codeQuestions 1 (earlier version: \"C3?\"): the correct "
                + "answer is wrong: running this code prints \"a12\"");
        assertThat(assessment.multipleChoiceQuestions()).extracting(MultipleChoiceQuestion::question)
                .contains("new-codeQuestions-1?").doesNotContain("C3?");
    }

    @Test
    void everyStageIsReportedInOrder() {
        flagged.add("S2?");
        List<GenerationStage> stages = new ArrayList<>();

        generator(true).generate(Seniority.MID, stages::add);

        assertThat(stages).containsExactly(GenerationStage.values());
    }

    @Test
    void stagesThatDoNotRunAreNotReported() {
        List<GenerationStage> stages = new ArrayList<>();

        generator(false).generate(Seniority.MID, stages::add);

        assertThat(stages).containsExactly(GenerationStage.WRITING_QUESTIONS, GenerationStage.CHECKING_QUESTIONS,
                GenerationStage.WRITING_OPEN_QUESTIONS);
    }

    @Test
    void aCancelStopsTheGenerationAtTheNextStage() {
        flagged.add("S2?");
        GenerationProgress cancelAtRewrite = stage -> {
            if (stage == GenerationStage.REWRITING) {
                throw new GenerationCancelledException();
            }
        };

        assertThatThrownBy(() -> generator(true).generate(Seniority.MID, cancelAtRewrite))
                .isInstanceOf(GenerationCancelledException.class);
        assertThat(schemaNames()).contains("review").doesNotContain("multiple_choice");
    }

    @Test
    void aCancelDuringTheRewriteOrReviewIsNotSwallowed() {
        flagged.add("S2?");
        onRewrite = () -> {
            throw new GenerationCancelledException();
        };
        assertThatThrownBy(() -> generator(true).generate(Seniority.MID))
                .isInstanceOf(GenerationCancelledException.class);

        // A cancel interrupts the thread; the model call then fails like any other call.
        onRewrite = () -> {
            Thread.currentThread().interrupt();
            throw new LlmException("The request to the model was interrupted.");
        };
        try {
            assertThatThrownBy(() -> generator(true).generate(Seniority.MID))
                    .isInstanceOf(GenerationCancelledException.class);
        } finally {
            Thread.interrupted();
        }

        onRewrite = null;
        onReview = () -> {
            Thread.currentThread().interrupt();
            throw new LlmException("The request to the model was interrupted.");
        };
        try {
            assertThatThrownBy(() -> generator(true).generate(Seniority.MID))
                    .isInstanceOf(GenerationCancelledException.class);
            assertThat(schemaNamesAfterWriting())
                    .containsExactly("review");
        } finally {
            Thread.interrupted();
        }
    }

    /** A random plan whose three code questions are of the kinds the snippet check runs. */
    private static QuestionPlan runnablePlan(Seniority level) {
        QuestionPlan plan = QuestionPlan.random(level, new Random(1));
        List<String> kinds = List.of("predict the output", "trace a value", "compile or run outcome");
        List<QuestionPlan.CodeQuestion> codeQuestions = IntStream.range(0, 3)
                .mapToObj(i -> new QuestionPlan.CodeQuestion(plan.codeQuestions().get(i).topic(),
                        QuestionKinds.byName(kinds.get(i)), plan.codeQuestions().get(i).theme()))
                .toList();
        return new QuestionPlan(plan.storyQuestions(), codeQuestions, plan.conceptQuestions(), plan.codeReview(),
                plan.design());
    }

    private LlmCodeQuestion snippetQuestion(String id, String snippet, String... answers) {
        correctAnswers.put(id, answers[0]);
        return new LlmCodeQuestion("Java Language", "predict the output", snippet, id + "?", "the printed output",
                "Because.", answers[0], wrong(id, answers));
    }

    private AssessmentGenerator generator(boolean review) {
        llm.prompts.clear();
        return new AssessmentGenerator(llm, new CodeRunner(), review);
    }

    private void firstCall(LlmClient.Prompt prompt) {
        Consumer<String> hook = onFirstCall;
        if (hook != null) {
            hook.accept(prompt.schemaName());
        }
    }

    private Object answer(LlmClient.Prompt prompt) {
        switch (prompt.schemaName()) {
            case "multiple_choice_stories" -> {
                firstCall(prompt);
                return new LlmMultipleChoiceSet(List.copyOf(stories), null, null);
            }
            case "multiple_choice_code" -> {
                firstCall(prompt);
                return new LlmMultipleChoiceSet(null, List.copyOf(code), null);
            }
            case "multiple_choice_concepts" -> {
                firstCall(prompt);
                return new LlmMultipleChoiceSet(null, null, List.copyOf(concepts));
            }
            case "multiple_choice" -> {
                if (onRewrite != null) {
                    onRewrite.run();
                }
                if (rewriteFails) {
                    throw new LlmException("down");
                }
                Map<String, Integer> sizes = groupSizes(prompt);
                return new LlmMultipleChoiceSet(
                        rewritten(sizes, "storyQuestions", id -> story(id, rewrittenAnswers.apply(id))),
                        rewritten(sizes, "codeQuestions", id -> code(id, rewrittenAnswers.apply(id))),
                        rewritten(sizes, "conceptQuestions", id -> concept(id, rewrittenAnswers.apply(id))));
            }
            case "review" -> {
                if (onReview != null) {
                    onReview.run();
                }
                if (reviewFails) {
                    throw new LlmException("down");
                }
                List<LlmReview> reviews = new ArrayList<>();
                String text = prompt.user();
                for (int n = 1; text.contains("\nQuestion " + n + "\n"); n++) {
                    String block = text.substring(text.indexOf("\nQuestion " + n + "\n"));
                    String question = block.lines().filter(l -> l.startsWith("Question: ")).findFirst().orElseThrow()
                            .substring("Question: ".length());
                    String id = question.substring(0, question.length() - 1);
                    reviews.add(new LlmReview("r", QuestionReviewerTest.letterOf(text, n,
                            correctAnswers.getOrDefault(id, "correct " + id)),
                            List.of(), false, flagged.contains(question)));
                }
                return new LlmReviews(reviews);
            }
            case "code_review_question" -> {
                firstCall(prompt);
                return new LlmCodeReview("Spring & Hibernate", "Refund service", "You review a refund service.",
                        List.of(new LlmReviewIssue("SECURITY", "findByName", "SQL from input.", "Bind it."),
                                new LlmReviewIssue("BUG", "refund", "Refunds twice.", "Check the state.")),
                        "class RefundService {\n    void refund() { }\n    List<Order> findByName(String n) { }\n}");
            }
            case "design_question" -> {
                firstCall(prompt);
                return new LlmDesign("System Design", "URL shortener", "You design a URL shortener.",
                        List.of("Short links", "Many reads", "Expiry"),
                        IntStream.rangeClosed(1, 5).mapToObj(i -> new LlmRubricItem("Point " + i, 2)).toList());
            }
            default -> throw new AssertionError(prompt.schemaName());
        }
    }

    private static <T> List<T> rewritten(Map<String, Integer> sizes, String group, Function<String, T> question) {
        if (!sizes.containsKey(group)) {
            return null;
        }
        return IntStream.rangeClosed(1, sizes.get(group))
                .mapToObj(i -> question.apply("new-" + group + "-" + i)).toList();
    }

    /** The groups the schema of a multiple-choice call asks for, with their sizes, in order. */
    @SuppressWarnings("unchecked")
    private static Map<String, Integer> groupSizes(LlmClient.Prompt prompt) {
        Map<String, Object> properties = (Map<String, Object>) prompt.schema().get("properties");
        Map<String, Integer> sizes = new LinkedHashMap<>();
        properties.forEach((name, array) -> sizes.put(name, (Integer) ((Map<String, Object>) array).get("minItems")));
        return sizes;
    }

    private static LlmStoryQuestion story(String id, String... answers) {
        return new LlmStoryQuestion("Concurrency", "next step", new LlmStory("Setting.", "Situation.", "Details."), "", id + "?",
                "a cause", "Because.", answers[0], wrong(id, answers));
    }

    private static LlmCodeQuestion code(String id, String... answers) {
        return new LlmCodeQuestion("Java Language", "predict the output", "int x = 1;\nSystem.out.println(x);",
                id + "?", "the printed output", "Because.", answers[0], wrong(id, answers));
    }

    private static LlmConceptQuestion concept(String id, String... answers) {
        return new LlmConceptQuestion("Collections", "concept check", id + "?", "a statement", "Because.",
                answers[0], wrong(id, answers));
    }

    /** answers[1..3] are the wrong answers; missing ones are filled in from the id. */
    private static List<LlmWrongAnswer> wrong(String id, String... answers) {
        List<LlmWrongAnswer> wrong = new ArrayList<>();
        for (int i = 1; i <= 3; i++) {
            String answer = i < answers.length ? answers[i] : "wrong " + i + " " + id;
            wrong.add(new LlmWrongAnswer("thinks " + answer, answer));
        }
        return wrong;
    }

    // --- only some groups written live (the rest comes from the question bank) ---

    @Test
    void onlyTheConceptGroupLiveMakesOneWriterCallAndTheReviewAndNoOpenQuestionCalls() {
        Set<String> reserved = Set.of("Concurrency", "Testing");
        Set<AssessmentPart> live = Set.of(AssessmentPart.CONCEPT);
        QuestionPlan plan = QuestionPlan.random(Seniority.MID, new Random(4), reserved, live);
        List<GenerationStage> stages = new ArrayList<>();

        AssessmentGenerator.GeneratedParts parts = generator(true).generateParts(Seniority.MID, plan, live,
                stages::add);

        assertThat(schemaNames()).containsExactly("multiple_choice_concepts", "review");
        assertThat(promptNamed("multiple_choice_concepts").user()).doesNotContain("Topic: Concurrency")
                .doesNotContain("Topic: Testing");
        assertThat(parts.concepts()).extracting(MultipleChoiceQuestion::question)
                .containsExactly("K1?", "K2?", "K3?", "K4?");
        assertThat(parts.stories()).isEmpty();
        assertThat(parts.code()).isEmpty();
        assertThat(parts.codeReview()).isNull();
        assertThat(parts.design()).isNull();
        assertThat(stages).containsExactly(GenerationStage.WRITING_QUESTIONS, GenerationStage.CHECKING_QUESTIONS,
                GenerationStage.REVIEWING);
        // The review sees only the four live questions.
        assertThat(promptNamed("review").user()).contains("Question 4").doesNotContain("Question 5");
    }

    @Test
    void aFlaggedLiveQuestionIsRewrittenAlone() {
        flagged.add("K2?");
        Set<AssessmentPart> live = Set.of(AssessmentPart.CONCEPT);
        QuestionPlan plan = QuestionPlan.random(Seniority.MID, new Random(4), Set.of("Testing"), live);

        AssessmentGenerator.GeneratedParts parts = generator(true).generateParts(Seniority.MID, plan, live,
                GenerationProgress.NONE);

        assertThat(schemaNames()).containsExactly("multiple_choice_concepts", "review", "multiple_choice");
        assertThat(groupSizes(rewritePrompt())).containsExactly(Map.entry("conceptQuestions", 1));
        assertThat(parts.concepts()).extracting(MultipleChoiceQuestion::question)
                .containsExactly("K1?", "new-conceptQuestions-1?", "K3?", "K4?");
    }

    @Test
    void onlyTheReviewAndDesignLiveMakeTheirTwoCallsAndNoQuestionReview() {
        Set<AssessmentPart> live = Set.of(AssessmentPart.REVIEW, AssessmentPart.DESIGN);
        QuestionPlan plan = QuestionPlan.random(Seniority.MID, new Random(4), Set.of(), live);
        List<GenerationStage> stages = new ArrayList<>();

        AssessmentGenerator.GeneratedParts parts = generator(true).generateParts(Seniority.MID, plan, live,
                stages::add);

        assertThat(schemaNames()).containsExactlyInAnyOrder("code_review_question", "design_question");
        assertThat(parts.codeReview().title()).isEqualTo("Refund service");
        assertThat(parts.design().title()).isEqualTo("URL shortener");
        assertThat(parts.stories()).isEmpty();
        assertThat(parts.code()).isEmpty();
        assertThat(parts.concepts()).isEmpty();
        // The multiple-choice stages never start, so the job shows them as skipped.
        assertThat(stages).containsExactly(GenerationStage.WRITING_OPEN_QUESTIONS);
    }

    @Test
    void storyAndCodeLiveWithoutOpenQuestionsReportsNoOpenQuestionStage() {
        Set<AssessmentPart> live = Set.of(AssessmentPart.STORY, AssessmentPart.CODE);
        QuestionPlan plan = QuestionPlan.random(Seniority.MID, new Random(5), Set.of("Collections", "Testing",
                "Exceptions", "Web & REST APIs"), live);
        List<GenerationStage> stages = new ArrayList<>();

        AssessmentGenerator.GeneratedParts parts = generator(false).generateParts(Seniority.MID, plan, live,
                stages::add);

        assertThat(schemaNames()).containsExactlyInAnyOrder("multiple_choice_stories", "multiple_choice_code");
        assertThat(parts.stories()).hasSize(3);
        assertThat(parts.code()).hasSize(3);
        assertThat(stages).containsExactly(GenerationStage.WRITING_QUESTIONS, GenerationStage.CHECKING_QUESTIONS);
    }

    @Test
    void aCancelBeforeAnyLiveCallSpendsNothing() {
        GenerationProgress cancelled = stage -> {
            throw new GenerationCancelledException();
        };
        Set<AssessmentPart> live = Set.of(AssessmentPart.REVIEW, AssessmentPart.DESIGN);
        QuestionPlan plan = QuestionPlan.random(Seniority.MID, new Random(4), Set.of(), live);

        assertThatThrownBy(() -> generator(true).generateParts(Seniority.MID, plan, live, cancelled))
                .isInstanceOf(GenerationCancelledException.class);
        assertThat(schemaNames()).isEmpty();
    }

    @Test
    void aCancelWhileWaitingForTheReviewAndDesignStops() {
        GenerationProgress cancelAtOpenQuestions = stage -> {
            if (stage == GenerationStage.WRITING_OPEN_QUESTIONS) {
                throw new GenerationCancelledException();
            }
        };
        Set<AssessmentPart> live = AssessmentPart.all();
        QuestionPlan plan = QuestionPlan.random(Seniority.MID, new Random(4), Set.of(), live);

        assertThatThrownBy(() -> generator(false).generateParts(Seniority.MID, plan, live, cancelAtOpenQuestions))
                .isInstanceOf(GenerationCancelledException.class);
    }
}
