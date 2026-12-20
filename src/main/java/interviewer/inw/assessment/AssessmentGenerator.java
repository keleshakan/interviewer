package interviewer.inw.assessment;

import interviewer.inw.grading.CodeRunner;
import interviewer.inw.grading.JudgeProgram;
import interviewer.inw.grading.SourceGuard;
import interviewer.inw.llm.LlmClient;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Generates assessments with the LLM (Claude): the multiple-choice questions and the coding questions
 * in separate calls, with checks and rewrites of the multiple-choice questions in between.
 */
@Service
public class AssessmentGenerator {

    private static final String SYSTEM_PROMPT = """
            You are a senior technical interviewer writing a programming assessment for a Java developer candidate.
            Questions must be original, unambiguous and appropriate for the given seniority level.
            Respond only with JSON matching the required schema.
            """;

    /** With fewer working tests than this, the coding answer is graded by the AI review only. */
    static final int MIN_TESTS = 3;

    /**
     * Output budget per multiple-choice question and per call. A senior question (three story paragraphs or a code
     * snippet, explanation, four options) is 600-1,200 tokens, so ten questions are 6,000-12,000 tokens; 1,500 each
     * plus the overhead covers that with margin. A call that is still cut off is retried once with twice the limit
     * (see {@link LlmClient#chatRetryingCutOff}). The limit also stops a model stuck repeating itself.
     */
    static final int TOKENS_PER_QUESTION = 1500;
    static final int TOKENS_OVERHEAD = 1000;

    /**
     * Per question in the three parallel first calls (see {@link #groupTokens}): a story is three paragraphs plus
     * the answers, a code question a long snippet, a concept question is short. Each call stays far below the old
     * 16,000 for ten questions, and its cut-off retry (twice the limit) stays under the retry cap.
     */
    static final int STORY_TOKENS_PER_QUESTION = 2000;
    static final int CODE_TOKENS_PER_QUESTION = 1800;
    static final int CONCEPT_TOKENS_PER_QUESTION = 1000;

    /** Two coding questions with statement, examples, starter code, reference solution, harness and tests: 2,500-4,500. */
    static final int MAX_CODING_TOKENS = 10000;

    /** The output limit for a multiple-choice call that writes this many questions. */
    static int multipleChoiceTokens(int questions) {
        return TOKENS_OVERHEAD + TOKENS_PER_QUESTION * questions;
    }

    /** At most this many multiple-choice questions are rewritten, so a bad review cannot double the waiting time. */
    static final int MAX_REWRITES = 4;

    private static final Logger log = LoggerFactory.getLogger(AssessmentGenerator.class);

    private final LlmClient llmClient;
    private final CodeRunner codeRunner;
    private final QuestionReviewer reviewer;
    private final SnippetVerifier snippetVerifier;
    private final boolean reviewEnabled;
    /**
     * Runs the parallel model calls of a generation (at most 4 threads alive, as only one generation runs at a time).
     * Platform daemon threads, like the generation thread itself; no thread exists until a generation starts.
     */
    private final ExecutorService pool;

    /**
     * @param reviewEnabled let the model solve the questions blind and rewrite the ones it flags (about one more
     *                      minute); the rule checks of {@link MultipleChoiceChecks} always run
     */
    @Autowired
    public AssessmentGenerator(LlmClient llmClient, CodeRunner codeRunner,
                               @Value("${assessment.review.enabled:true}") boolean reviewEnabled) {
        this(llmClient, codeRunner, reviewEnabled, Executors.newCachedThreadPool(
                Thread.ofPlatform().name("generation-part-", 0).daemon().factory()));
    }

    /** With a given pool, so tests can see when a part has completely finished. */
    AssessmentGenerator(LlmClient llmClient, CodeRunner codeRunner, boolean reviewEnabled, ExecutorService pool) {
        this.pool = pool;
        this.llmClient = llmClient;
        this.codeRunner = codeRunner;
        this.reviewer = new QuestionReviewer(llmClient);
        this.snippetVerifier = new SnippetVerifier(codeRunner);
        this.reviewEnabled = reviewEnabled;
    }

    @PreDestroy
    void shutdown() {
        pool.shutdownNow();
    }

    /**
     * Writes the multiple-choice questions in three parallel calls (stories, code, concepts) beside the coding
     * call, then checks the merged ten questions (rules, then a blind review by the model) and rewrites the flagged
     * ones. Separate calls keep each prompt focused, give each part its own answer budget and shorten the wait.
     */
    public GeneratedAssessment generate(Seniority seniority) {
        return generate(seniority, GenerationProgress.NONE);
    }

    /**
     * As {@link #generate(Seniority)}, telling {@code progress} when each stage starts. A progress that throws
     * {@link GenerationCancelledException} stops the generation; an interrupt of this thread does too.
     */
    public GeneratedAssessment generate(Seniority seniority, GenerationProgress progress) {
        return generate(seniority, QuestionPlan.random(seniority, ThreadLocalRandom.current()), progress);
    }

    /** With a given plan, so tests can choose the kinds of the questions. */
    GeneratedAssessment generate(Seniority seniority, QuestionPlan plan) {
        return generate(seniority, plan, GenerationProgress.NONE);
    }

    GeneratedAssessment generate(Seniority seniority, QuestionPlan plan, GenerationProgress progress) {
        GeneratedParts parts = generateParts(seniority, plan, AssessmentPart.all(), progress);
        return new GeneratedAssessment(GeneratedAssessment.interleave(parts.stories(), parts.code(), parts.concepts()),
                parts.coding());
    }

    /**
     * The questions of each group that was written, ready for the candidate; a group that was not asked for is empty.
     * Each group is shuffled and cleaned of real names on its own, so the result of a group does not depend on the
     * others.
     */
    record GeneratedParts(List<GeneratedAssessment.MultipleChoiceQuestion> stories,
                          List<GeneratedAssessment.MultipleChoiceQuestion> code,
                          List<GeneratedAssessment.MultipleChoiceQuestion> concepts,
                          List<GeneratedAssessment.CodingQuestion> coding) {
    }

    /**
     * Writes only the {@code live} groups, with the checks, blind review and rewrites over those questions alone: the
     * rest of the assessment comes from the question bank and is not looked at again. A stage that has nothing to do
     * is never reported, so the job shows it as skipped.
     */
    GeneratedParts generateParts(Seniority seniority, QuestionPlan plan, Set<AssessmentPart> live,
                                 GenerationProgress progress) {
        log.debug("Question plan:\n{}", plan.describe());
        boolean writesChoices = live.contains(AssessmentPart.STORY) || live.contains(AssessmentPart.CODE)
                || live.contains(AssessmentPart.CONCEPT);

        try (GenerationParts parts = new GenerationParts(pool)) {
            // Before any call, so a job cancelled while queued spends no quota.
            progress.stage(writesChoices ? GenerationStage.WRITING_QUESTIONS : GenerationStage.WRITING_CODING);
            // The coding call goes first: it is the slowest to finish, and the shorter parts then wait for a slot.
            CodingPart coding = live.contains(AssessmentPart.CODING) ? startCoding(parts, seniority, plan) : null;
            GenerationParts.Part<LlmMultipleChoiceSet> stories = live.contains(AssessmentPart.STORY)
                    ? parts.start("stories", () -> writeGroup(seniority, plan, Group.STORY)) : null;
            GenerationParts.Part<LlmMultipleChoiceSet> code = live.contains(AssessmentPart.CODE)
                    ? parts.start("code", () -> writeGroup(seniority, plan, Group.CODE)) : null;
            GenerationParts.Part<LlmMultipleChoiceSet> concepts = live.contains(AssessmentPart.CONCEPT)
                    ? parts.start("concepts", () -> writeGroup(seniority, plan, Group.CONCEPT)) : null;
            // A failure of the coding part also ends this wait.
            parts.awaitAll(Stream.of(stories, code, concepts).filter(Objects::nonNull)
                    .toArray(GenerationParts.Part<?>[]::new));

            // Only this thread reports stages; the coding part is checked at every stage boundary.
            GenerationProgress checked = stage -> {
                parts.failIfAnyFailed();
                progress.stage(stage);
            };
            List<GeneratedAssessment.MultipleChoiceQuestion> storyQuestions = List.of();
            List<GeneratedAssessment.MultipleChoiceQuestion> codeQuestions = List.of();
            List<GeneratedAssessment.MultipleChoiceQuestion> conceptQuestions = List.of();
            if (writesChoices) {
                // Fixed order, never the order the calls finished in.
                MultipleChoiceSet questions = MultipleChoiceSet.of(new LlmMultipleChoiceSet(
                        stories == null ? null : stories.get().storyQuestions(),
                        code == null ? null : code.get().codeQuestions(),
                        concepts == null ? null : concepts.get().conceptQuestions()));
                improve(seniority, plan, questions, checked);
                storyQuestions = shuffleOptions(withoutRealNames(questions.group(Group.STORY)));
                codeQuestions = shuffleOptions(withoutRealNames(questions.group(Group.CODE)));
                conceptQuestions = shuffleOptions(withoutRealNames(questions.group(Group.CONCEPT)));
            }

            List<GeneratedAssessment.CodingQuestion> codingQuestions = List.of();
            if (coding != null) {
                // Normally already finished, so these two stages flash by. Reported already when nothing else is live.
                if (writesChoices) {
                    checked.stage(GenerationStage.WRITING_CODING);
                }
                coding.awaitWritten();
                checked.stage(GenerationStage.TESTING_CODING);
                codingQuestions = coding.get();
            }
            return new GeneratedParts(storyQuestions, codeQuestions, conceptQuestions, codingQuestions);
        }
    }

    /** Whether the blind review is on; the question bank refuses to run without it (unreviewed is not checked). */
    public boolean isReviewEnabled() {
        return reviewEnabled;
    }

    /**
     * Writes one group of questions for the question bank (3 story, 3 code or 4 concept questions, or 2 coding
     * questions) and returns only the ones that came out clean, never rewriting. Runs on the calling thread, one model
     * call at a time, so the bank job stays within one {@code claude} process. Throws
     * {@link GenerationCancelledException} when {@code progress} does or the thread is interrupted.
     *
     * @throws IllegalStateException when the review is switched off: the bank only keeps reviewed questions
     */
    public GeneratedBatch generateBatch(Seniority seniority, GeneratedBatch.Kind kind, GenerationProgress progress) {
        return generateBatch(seniority, kind, QuestionPlan.random(seniority, ThreadLocalRandom.current()), progress);
    }

    /** With a given plan, so tests can choose the kinds of the questions. */
    GeneratedBatch generateBatch(Seniority seniority, GeneratedBatch.Kind kind, QuestionPlan plan,
                                 GenerationProgress progress) {
        if (!reviewEnabled && kind != GeneratedBatch.Kind.CODING) {
            throw new IllegalStateException("The question bank needs assessment.review.enabled=true.");
        }
        try {
            return kind == GeneratedBatch.Kind.CODING ? codingBatch(seniority, plan, progress)
                    : multipleChoiceBatch(seniority, kind, plan, progress);
        } catch (GenerationCancelledException e) {
            throw e;
        } catch (RuntimeException e) {
            // A cancel interrupts the model call, which then fails like any other call: that must stop the job.
            GenerationCancelledException.throwIfInterrupted();
            throw e;
        }
    }

    private GeneratedBatch multipleChoiceBatch(Seniority seniority, GeneratedBatch.Kind kind, QuestionPlan plan,
                                               GenerationProgress progress) {
        Group group = switch (kind) {
            case STORY -> Group.STORY;
            case CODE -> Group.CODE;
            case CONCEPT -> Group.CONCEPT;
            case CODING -> throw new IllegalArgumentException(kind.name());
        };
        progress.stage(GenerationStage.WRITING_QUESTIONS);
        LlmMultipleChoiceSet written = writeGroup(seniority, plan, group);
        MultipleChoiceSet questions = MultipleChoiceSet.of(new LlmMultipleChoiceSet(
                group == Group.STORY ? written.storyQuestions() : null,
                group == Group.CODE ? written.codeQuestions() : null,
                group == Group.CONCEPT ? written.conceptQuestions() : null));
        List<Slot> slots = questions.slots();
        for (Slot slot : slots) {
            questions.set(slot, withoutRealNames(List.of(questions.get(slot))).getFirst());
        }

        Findings findings = find(seniority, plan, questions, progress);
        if (!findings.reviewCompleted()) {
            log.warn("The review of the {} questions did not complete; none of them is kept", group.field);
            return new GeneratedBatch(seniority, kind, slots.size(), List.of(), List.of(), true);
        }
        List<GeneratedBatch.CheckedQuestion> clean = new ArrayList<>();
        for (Slot slot : slots) {
            List<String> problems = findings.problems().get(slot);
            if (problems != null) {
                log.info("Dropping {}: {}", slot, String.join("; ", problems));
                continue;
            }
            LlmMultipleChoice q = questions.get(slot);
            SnippetVerifier.Verdict verdict = findings.verdicts().get(slot);
            QuestionKinds.Kind planned = switch (group) {
                case STORY -> plan.storyQuestions().get(slot.index()).kind();
                case CODE -> plan.codeQuestions().get(slot.index()).kind();
                case CONCEPT -> plan.conceptQuestions().get(slot.index()).kind();
            };
            String topic = switch (group) {
                case STORY -> plan.storyQuestions().get(slot.index()).topic();
                case CODE -> plan.codeQuestions().get(slot.index()).topic();
                case CONCEPT -> plan.conceptQuestions().get(slot.index()).topic();
            };
            // The plan's kind and topic are what the prompt asked for, and they are always known ones.
            clean.add(new GeneratedBatch.CheckedQuestion(group.name().toLowerCase(Locale.ROOT), planned.name(),
                    planned.asksWhatIsWrong(), topic, q.scenario(), q.code(), q.question(), q.correctAnswer(),
                    q.wrongAnswers().stream().map(LlmWrongAnswer::answer).toList(), q.explanation(),
                    verdict != null && verdict.status() == SnippetVerifier.Status.MATCH));
        }
        log.info("{} of {} {} questions passed every check", clean.size(), slots.size(), group.field);
        return new GeneratedBatch(seniority, kind, slots.size(), List.copyOf(clean), List.of(), false);
    }

    private GeneratedBatch codingBatch(Seniority seniority, QuestionPlan plan, GenerationProgress progress) {
        progress.stage(GenerationStage.WRITING_CODING);
        LlmCodingSet output = askCoding(seniority, plan);
        progress.stage(GenerationStage.TESTING_CODING);
        List<GeneratedAssessment.CodingQuestion> tested = testCoding(output, plan);
        List<GeneratedBatch.CheckedCoding> clean = new ArrayList<>();
        for (int i = 0; i < tested.size(); i++) {
            // No tests means the reference did not run or its outputs say nothing (see toCodingQuestion).
            if (tested.get(i).testCases().size() >= MIN_TESTS) {
                clean.add(new GeneratedBatch.CheckedCoding(plan.codingQuestions().get(i).pattern().name(),
                        tested.get(i)));
            }
        }
        log.info("{} of {} coding questions have working tests", clean.size(), tested.size());
        return new GeneratedBatch(seniority, GeneratedBatch.Kind.CODING, tested.size(), List.of(),
                List.copyOf(clean), false);
    }

    /** What a group's first call writes and how many tokens it may use (the groups differ in length). */
    static int groupTokens(Group group, int questions) {
        int perQuestion = switch (group) {
            case STORY -> STORY_TOKENS_PER_QUESTION;
            case CODE -> CODE_TOKENS_PER_QUESTION;
            case CONCEPT -> CONCEPT_TOKENS_PER_QUESTION;
        };
        return TOKENS_OVERHEAD + perQuestion * questions;
    }

    /** One of the three parallel first calls; runs on a worker thread and never reports progress. */
    private LlmMultipleChoiceSet writeGroup(Seniority seniority, QuestionPlan plan, Group group) {
        int stories = group == Group.STORY ? AssessmentSchema.STORY_QUESTIONS : 0;
        int code = group == Group.CODE ? AssessmentSchema.CODE_QUESTIONS : 0;
        int concepts = group == Group.CONCEPT ? AssessmentSchema.CONCEPT_QUESTIONS : 0;
        int size = stories + code + concepts;
        List<Integer> indexes = IntStream.range(0, size).boxed().toList();
        String planText = plan.describeMultipleChoice(group == Group.STORY ? indexes : List.of(),
                group == Group.CODE ? indexes : List.of(), group == Group.CONCEPT ? indexes : List.of());
        String schemaName = switch (group) {
            case STORY -> "multiple_choice_stories";
            case CODE -> "multiple_choice_code";
            case CONCEPT -> "multiple_choice_concepts";
        };
        LlmMultipleChoiceSet output = llmClient.chatRetryingCutOff(new LlmClient.Prompt(SYSTEM_PROMPT,
                multipleChoicePrompt(seniority, stories, code, concepts, planText, ""), schemaName,
                AssessmentSchema.multipleChoice(stories, code, concepts), groupTokens(group, size)),
                LlmMultipleChoiceSet.class);
        // The schema should already guarantee this; checked anyway in case the server ignores response_format.
        boolean complete = switch (group) {
            case STORY -> hasSize(output.storyQuestions(), size);
            case CODE -> hasSize(output.codeQuestions(), size);
            case CONCEPT -> hasSize(output.conceptQuestions(), size);
        };
        if (!complete) {
            throw new AssessmentGenerationException("The model returned an incomplete assessment. Please try again.");
        }
        return output;
    }

    /** The coding questions, written and tested beside the multiple-choice calls. */
    private record CodingPart(GenerationParts parts, GenerationParts.Part<List<GeneratedAssessment.CodingQuestion>> part,
                              CountDownLatch written) {

        /** Waits until the model's answer is written and checked (the reference runs may still be going). */
        void awaitWritten() {
            try {
                written.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new GenerationCancelledException();
            }
            parts.failIfAnyFailed();
        }

        List<GeneratedAssessment.CodingQuestion> get() {
            parts.awaitAll(part);
            return part.get();
        }
    }

    private CodingPart startCoding(GenerationParts parts, Seniority seniority, QuestionPlan plan) {
        CountDownLatch written = new CountDownLatch(1);
        return new CodingPart(parts, parts.start("coding", () -> writeCoding(seniority, plan, written)), written);
    }

    /** The questions with every real company, app or brand the model still wrote replaced (see {@link RealNames}). */
    static List<LlmMultipleChoice> withoutRealNames(List<LlmMultipleChoice> questions) {
        return questions.stream().map(q -> {
            List<String> texts = new ArrayList<>(List.of(orEmptyText(q.scenario()), orEmptyText(q.code()),
                    orEmptyText(q.question()), orEmptyText(q.correctAnswer()), orEmptyText(q.explanation())));
            q.wrongAnswers().forEach(w -> texts.add(orEmptyText(w.answer())));
            if (texts.stream().noneMatch(RealNames::contains)) {
                return q;
            }
            log.info("Replacing a real company or product name in \"{}\"", shorten(q.question()));
            return new LlmMultipleChoice(q.topic(), q.kind(), RealNames.replace(q.scenario()),
                    RealNames.replace(q.code()), RealNames.replace(q.question()), RealNames.replace(q.correctAnswer()),
                    q.wrongAnswers().stream()
                            .map(w -> new LlmWrongAnswer(w.mistake(), RealNames.replace(w.answer())))
                            .toList(),
                    RealNames.replace(q.explanation()));
        }).toList();
    }

    private static String orEmptyText(String text) {
        return text == null ? "" : text;
    }

    /**
     * Checks every question and rewrites the ones that fail: first those that break a rule or whose snippet, run,
     * contradicts the answer key (see {@link SnippetVerifier}), then those with a soft problem (asking what is wrong
     * against their kind, or wrong answers unrelated to the question), then those the review flags, at most
     * {@link #MAX_REWRITES}. A question that still breaks a rule afterward fails the assessment; one whose key is
     * still contradicted gets the wrong answer the run proves right as its key, or fails the assessment. The other
     * problems only cost a rewrite.
     *
     * @return the snippet check of every code question, as it stands at the end
     */
    Map<Slot, SnippetVerifier.Verdict> improve(Seniority seniority, QuestionPlan plan, MultipleChoiceSet questions,
                                               GenerationProgress progress) {
        List<Slot> slots = questions.slots();
        Findings findings = find(seniority, plan, questions, progress);
        Map<Slot, List<String>> toRewrite = findings.problems();
        Map<Slot, SnippetVerifier.Verdict> verdicts = findings.verdicts();
        // Same as when they were found: the questions have not changed since. Only a malformed question has no
        // verdict, and only a code question with a MISMATCH verdict is in this list.
        Set<Slot> broken = slots.stream()
                .filter(slot -> !MultipleChoiceChecks.problems(questions.get(slot), slot.group() == Group.CODE)
                        .isEmpty())
                .collect(Collectors.toUnmodifiableSet());
        List<Slot> mismatched = slots.stream()
                .filter(slot -> verdicts.containsKey(slot)
                        && verdicts.get(slot).status() == SnippetVerifier.Status.MISMATCH)
                .toList();
        if (toRewrite.isEmpty()) {
            log.info("All {} multiple-choice questions passed the checks", slots.size());
        } else {
            Map<Slot, List<String>> chosen = new LinkedHashMap<>();
            toRewrite.forEach((slot, reasons) -> {
                if (chosen.size() < MAX_REWRITES) {
                    chosen.put(slot, reasons);
                    log.info("Rewriting {}: {}", slot, String.join("; ", reasons));
                } else {
                    log.info("Not rewriting {} (at most {} rewrites): {}", slot, MAX_REWRITES,
                            String.join("; ", reasons));
                }
            });
            progress.stage(GenerationStage.REWRITING);
            rewrite(seniority, plan, questions, chosen, verdicts);
        }
        for (Slot slot : broken) {
            if (!MultipleChoiceChecks.problems(questions.get(slot), slot.group() == Group.CODE).isEmpty()) {
                throw new AssessmentGenerationException("The model returned a malformed question. Please try again.");
            }
        }
        for (Slot slot : mismatched) {
            SnippetVerifier.Verdict verdict = verdicts.get(slot);
            if (verdict.status() != SnippetVerifier.Status.MISMATCH) {
                continue;
            }
            if (verdict.wrongAnswerIndex() < 0) {
                throw new AssessmentGenerationException(
                        "The model returned a question with a wrong answer. Please try again.");
            }
            // The run proves one of the wrong answers right: a minutes-long generation should not fail for that.
            questions.set(slot, swapCorrectAnswer(questions.get(slot), verdict));
            verdicts.put(slot, new SnippetVerifier.Verdict(SnippetVerifier.Status.MATCH, verdict.actual(), null, -1,
                    null));
            log.info("Swapped the correct answer of {} for the one running the code gives", slot);
        }
        return verdicts;
    }

    /**
     * What is wrong with each multiple-choice question: rule problems, a snippet whose run contradicts the key, soft
     * problems and, when enabled, what the blind review flags. A question without an entry in {@code problems} passed
     * every check that ran. Does not rewrite anything, so the question bank can use it alone.
     *
     * @param problems         by slot, the reasons in the order they were found; only questions with a problem
     * @param verdicts         the snippet check of every code question that is not malformed
     * @param reviewCompleted  the review ran and answered for every question (false when it is switched off, failed
     *                         or was incomplete: the questions are then not reviewed)
     */
    record Findings(Map<Slot, List<String>> problems, Map<Slot, SnippetVerifier.Verdict> verdicts,
                    boolean reviewCompleted) {
    }

    Findings find(Seniority seniority, QuestionPlan plan, MultipleChoiceSet questions, GenerationProgress progress) {
        progress.stage(GenerationStage.CHECKING_QUESTIONS);
        List<Slot> slots = questions.slots();
        Map<Slot, List<String>> toRewrite = new LinkedHashMap<>();
        for (Slot slot : slots) {
            List<String> problems = MultipleChoiceChecks.problems(questions.get(slot), slot.group() == Group.CODE);
            if (!problems.isEmpty()) {
                toRewrite.put(slot, new ArrayList<>(problems));
            }
        }
        Set<Slot> broken = Set.copyOf(toRewrite.keySet());
        // A malformed question is rewritten anyway; its replacement is checked in rewrite().
        Map<Slot, SnippetVerifier.Verdict> verdicts = new LinkedHashMap<>();
        for (Slot slot : slots) {
            if (slot.group() == Group.CODE && !broken.contains(slot)) {
                SnippetVerifier.Verdict verdict = verifySnippet(plan, slot, questions.get(slot));
                verdicts.put(slot, verdict);
                if (verdict.status() == SnippetVerifier.Status.MISMATCH) {
                    toRewrite.computeIfAbsent(slot, s -> new ArrayList<>()).add(verdict.problem());
                }
            }
        }
        for (Slot slot : slots) {
            List<String> problems = MultipleChoiceChecks.softProblems(questions.get(slot));
            if (!problems.isEmpty() && !toRewrite.containsKey(slot)) {
                toRewrite.put(slot, problems);
            }
        }
        boolean reviewCompleted = false;
        if (reviewEnabled) {
            progress.stage(GenerationStage.REVIEWING);
            Optional<List<List<String>>> review = reviewer.review(seniority,
                    slots.stream().map(questions::get).toList(), ThreadLocalRandom.current());
            reviewCompleted = review.isPresent();
            // A review that did not complete flags nothing: the generation goes on with unreviewed questions.
            List<List<String>> reviews = review.orElseGet(() -> QuestionReviewer.noFlags(slots.size()));
            for (int i = 0; i < slots.size(); i++) {
                if (!reviews.get(i).isEmpty() && !toRewrite.containsKey(slots.get(i))) {
                    toRewrite.put(slots.get(i), reviews.get(i));
                }
            }
        }
        return new Findings(toRewrite, verdicts, reviewCompleted);
    }

    private SnippetVerifier.Verdict verifySnippet(QuestionPlan plan, Slot slot, LlmMultipleChoice question) {
        return snippetVerifier.verify(plan.codeQuestions().get(slot.index()).kind().name(), question);
    }

    /** The question with the proven wrong answer as its key; the old key becomes a wrong answer. */
    static LlmMultipleChoice swapCorrectAnswer(LlmMultipleChoice q, SnippetVerifier.Verdict verdict) {
        List<LlmWrongAnswer> wrong = new ArrayList<>(q.wrongAnswers());
        LlmWrongAnswer proven = wrong.get(verdict.wrongAnswerIndex());
        wrong.set(verdict.wrongAnswerIndex(), new LlmWrongAnswer("Traced the code incorrectly.", q.correctAnswer()));
        return new LlmMultipleChoice(q.topic(), q.kind(), q.scenario(), q.code(), q.question(), proven.answer(),
                List.copyOf(wrong), verdict.explanation());
    }

    /**
     * Asks for new versions of the given questions in one call; a new version is used only if it passes the rules,
     * asks what its kind asks and, for a code question, running its snippet does not contradict its answer key.
     */
    private void rewrite(Seniority seniority, QuestionPlan plan, MultipleChoiceSet questions,
                         Map<Slot, List<String>> toRewrite, Map<Slot, SnippetVerifier.Verdict> verdicts) {
        List<Slot> slots = toRewrite.keySet().stream().sorted().toList();
        Map<Group, List<Slot>> byGroup = new EnumMap<>(Group.class);
        for (Group group : Group.values()) {
            byGroup.put(group, slots.stream().filter(slot -> slot.group() == group).toList());
        }
        StringBuilder problems = new StringBuilder("""
                These questions replace earlier versions that had problems. Write completely new questions for
                the same plan entries, and avoid these problems:
                """);
        for (Group group : Group.values()) {
            List<Slot> groupSlots = byGroup.get(group);
            for (int n = 0; n < groupSlots.size(); n++) {
                Slot slot = groupSlots.get(n);
                problems.append("- ").append(group.field).append(' ').append(n + 1).append(" (earlier version: \"")
                        .append(shorten(questions.get(slot).question())).append("\"): ")
                        .append(String.join("; ", toRewrite.get(slot))).append('\n');
            }
        }
        int stories = byGroup.get(Group.STORY).size();
        int code = byGroup.get(Group.CODE).size();
        int concepts = byGroup.get(Group.CONCEPT).size();
        String planText = plan.describeMultipleChoice(indexes(byGroup.get(Group.STORY)),
                indexes(byGroup.get(Group.CODE)), indexes(byGroup.get(Group.CONCEPT)));
        LlmMultipleChoiceSet output;
        try {
            output = llmClient.chatRetryingCutOff(new LlmClient.Prompt(SYSTEM_PROMPT,
                    multipleChoicePrompt(seniority, stories, code, concepts, planText, problems.toString()),
                    "multiple_choice", AssessmentSchema.multipleChoice(stories, code, concepts),
                    multipleChoiceTokens(stories + code + concepts)), LlmMultipleChoiceSet.class);
        } catch (GenerationCancelledException e) {
            throw e;
        } catch (RuntimeException e) {
            // A cancel interrupts the model call, which then fails like any other call: that must stop the job.
            GenerationCancelledException.throwIfInterrupted();
            log.warn("Rewriting {} questions failed; the earlier versions are kept", slots.size(), e);
            return;
        }
        MultipleChoiceSet rewritten = MultipleChoiceSet.of(output);
        for (Group group : Group.values()) {
            List<Slot> groupSlots = byGroup.get(group);
            List<LlmMultipleChoice> candidates = rewritten.group(group);
            for (int n = 0; n < groupSlots.size(); n++) {
                Slot slot = groupSlots.get(n);
                LlmMultipleChoice candidate = n < candidates.size() ? candidates.get(n) : null;
                List<String> remaining = new ArrayList<>(candidate == null ? List.of("it is missing")
                        : MultipleChoiceChecks.problems(candidate, group == Group.CODE));
                if (candidate != null) {
                    remaining.addAll(MultipleChoiceChecks.softProblems(candidate));
                }
                SnippetVerifier.Verdict verdict = null;
                if (remaining.isEmpty() && group == Group.CODE) {
                    verdict = verifySnippet(plan, slot, candidate);
                    if (verdict.status() == SnippetVerifier.Status.MISMATCH) {
                        remaining.add(verdict.problem());
                    }
                }
                if (remaining.isEmpty()) {
                    questions.set(slot, candidate);
                    if (verdict != null) {
                        verdicts.put(slot, verdict);
                    }
                    log.info("Rewrote {}", slot);
                } else {
                    log.info("The new version of {} is not used: {}", slot, String.join("; ", remaining));
                }
            }
        }
    }

    /**
     * Runs on a worker thread and never reports progress. {@code written} is released as soon as the model's answer
     * is checked (also when that fails), so the job thread never waits for a part that has already given up.
     */
    private List<GeneratedAssessment.CodingQuestion> writeCoding(Seniority seniority, QuestionPlan plan,
                                                                 CountDownLatch written) {
        LlmCodingSet output;
        try {
            output = askCoding(seniority, plan);
        } finally {
            written.countDown();
        }
        return testCoding(output, plan);
    }

    /** The model's coding answer, checked for size and length. */
    private LlmCodingSet askCoding(Seniority seniority, QuestionPlan plan) {
        LlmCodingSet output = llmClient.chatRetryingCutOff(new LlmClient.Prompt(SYSTEM_PROMPT,
                codingPrompt(seniority, plan), "coding", AssessmentSchema.coding(AssessmentSchema.CODING_QUESTIONS),
                MAX_CODING_TOKENS),
                LlmCodingSet.class);
        if (!hasSize(output.codingQuestions(), AssessmentSchema.CODING_QUESTIONS)
                || output.codingQuestions().stream().anyMatch(q -> q == null)) {
            throw new AssessmentGenerationException("The model returned an incomplete assessment. Please try again.");
        }
        // Coding questions are not rewritten: one that breaks the length limits fails the assessment.
        for (LlmCodingQuestion q : output.codingQuestions()) {
            List<String> tooLong = codingLengthProblems(q);
            if (!tooLong.isEmpty()) {
                log.warn("A coding question breaks the length limits: {}", String.join("; ", tooLong));
                throw new AssessmentGenerationException(
                        "The model returned a malformed question. Please try again.");
            }
        }
        return output;
    }

    /** Runs each reference solution to build the hidden tests. */
    private List<GeneratedAssessment.CodingQuestion> testCoding(LlmCodingSet output, QuestionPlan plan) {
        List<GeneratedAssessment.CodingQuestion> coding = new ArrayList<>();
        for (int i = 0; i < AssessmentSchema.CODING_QUESTIONS; i++) {
            coding.add(toCodingQuestion(output.codingQuestions().get(i), plan.codingQuestions().get(i).difficulty()));
        }
        return List.copyOf(coding);
    }

    /** The fields of a coding question longer than {@link AssessmentSchema} allows (with the tolerance). */
    static List<String> codingLengthProblems(LlmCodingQuestion q) {
        List<String> problems = new ArrayList<>();
        MultipleChoiceChecks.checkLength(problems, "the title", q.title(), AssessmentSchema.MAX_SHORT);
        MultipleChoiceChecks.checkLength(problems, "the description", q.description(), AssessmentSchema.MAX_TEXT);
        MultipleChoiceChecks.checkLength(problems, "the constraints", q.constraints(), AssessmentSchema.MAX_TEXT);
        MultipleChoiceChecks.checkLength(problems, "the starter code", q.starterCode(), AssessmentSchema.MAX_CODE);
        MultipleChoiceChecks.checkLength(problems, "the reference solution", q.referenceSolution(),
                AssessmentSchema.MAX_CODE);
        MultipleChoiceChecks.checkLength(problems, "the harness", q.harness(), AssessmentSchema.MAX_CODE);
        if (q.parameterNames() != null) {
            q.parameterNames().forEach(n -> MultipleChoiceChecks.checkLength(problems, "a parameter name", n,
                    AssessmentSchema.MAX_SHORT));
        }
        if (q.examples() != null) {
            for (LlmExample e : q.examples()) {
                if (e != null) {
                    MultipleChoiceChecks.checkLength(problems, "an example input", e.input(),
                            AssessmentSchema.MAX_SHORT);
                    MultipleChoiceChecks.checkLength(problems, "an example output", e.output(),
                            AssessmentSchema.MAX_SHORT);
                }
            }
        }
        if (q.testInputs() != null) {
            q.testInputs().forEach(t -> MultipleChoiceChecks.checkLength(problems, "a test input", t,
                    AssessmentSchema.MAX_SHORT));
        }
        return problems;
    }

    /**
     * The prompt for multiple-choice questions; a group with no questions is left out.
     *
     * @param planText the plan entries of exactly these questions
     * @param extra    more instructions (the problems of earlier versions when rewriting), or empty
     */
    static String multipleChoicePrompt(Seniority seniority, int stories, int code, int concepts, String planText,
                                       String extra) {
        StringBuilder text = new StringBuilder("""
                Write multiple-choice questions for a programming assessment for a %s Java developer (%s)

                Difficulty for this level:
                %s
                Each question is on the topic the plan below gives it.
                """.formatted(seniority.label(), seniority.description(), seniority.multipleChoiceGuidance()));
        if (stories > 0) {
            text.append("""
                    storyQuestions: exactly %d questions that start with a story (see Storytelling below).
                       The question asks something that can only be answered by reasoning about its story.
                       When the story involves code, the code field holds it; otherwise code is an empty string.
                    """.formatted(stories));
        }
        if (code > 0) {
            text.append("""
                    codeQuestions: exactly %d questions about a code snippet built around its planned theme. The
                       theme is what the snippet demonstrates, not necessarily a bug.
                       The code field always holds the complete snippet, as long and as difficult as the guidance for
                       this level says: real Java (or SQL for a database theme) with real line breaks, never a
                       description of code and never only a method name. The question refers to "this code" and does
                       not repeat it. Do not name the pitfall in the code, in comments or in the question.
                    """.formatted(code));
        }
        if (concepts > 0) {
            text.append("""
                    conceptQuestions: exactly %d short, direct questions without a story or code.
                    """.formatted(concepts));
        }
        text.append("""
                Every question is of the kind the plan gives it: ask exactly the question that kind describes. Only a
                question of kind find the bug, choose the fix or find the cause may ask what is wrong, what the bug or
                problem is, or how to fix it.
                Answers, in every question (fill in the fields in this order):
                - answerFormat says what all four answers are, such as "the printed output", "a Map
                  implementation" or "a statement about HashMap iteration order".
                - explanation works out the correct answer step by step (trace the code when there is code), without
                  letters or positions: the answers are shuffled.
                - Each of the 3 wrongAnswers starts from its mistake, a common misconception about this exact
                  question, and is what a candidate with that misconception would choose: a near miss of the same
                  kind and subject as the correct answer, never something a candidate could rule out just because it
                  is about something else. Example: for "Which Map keeps its keys in insertion order?",
                  LinkedHashMap, HashMap, TreeMap and Hashtable are good answers; "Add a database index" is not.
                - All four answers are in the answerFormat and about equally long, so the correct one does not stand
                  out.
                - Exactly one answer is correct beyond reasonable doubt. The question states every fact needed, such
                  as the input data or the Java version; a best practice or compare options question states the
                  situation and constraint that make only one answer right, never just "which is best". Prefer
                  concrete behaviour (what happens, what is printed) over matters of taste.
                - Never write "all of the above", "none of the above" or "both" answers.
                - Never name a real company, app or brand (such as Spotify, Netflix, Uber or Amazon) in a story,
                  question, answer or code; invent a name instead. Real technologies (Java, Spring, PostgreSQL,
                  Kafka, Amazon S3) are fine.
                """);
        if (stories > 0) {
            text.append("""
                    Storytelling: the story questions start with a scenario, a story addressed to the candidate as
                    "you", in three paragraphs: the setting, what happened, and the details to work with. Use the
                    setting, role and opening the plan gives each story, and never begin a story with "You are". Make
                    it vivid and concrete: named colleagues, service names, real numbers, times and error messages.
                    Call the company by the invented name the plan gives it. Never reuse a company name, a
                    colleague's name or a sentence in another story. The story holds
                    everything needed to answer but never gives the answer away. The question comes after the story
                    and is short.
                    """);
        }
        if (!extra.isBlank()) {
            text.append('\n').append(extra.strip()).append('\n');
        }
        text.append("\nPlan (follow it exactly; it keeps the questions varied):\n").append(planText);
        return text.toString();
    }

    /** The prompt for the LeetCode-style coding questions. */
    static String codingPrompt(Seniority seniority, QuestionPlan plan) {
        return """
                Write coding questions for a programming assessment for a %s Java developer (%s)

                Difficulty for this level:
                %s
                codingQuestions: exactly %d original LeetCode-style problems, each of the difficulty and pattern the
                plan gives it, so the problems need different techniques. Do not reuse a well-known problem (such as
                Two Sum or Valid Parentheses), never name a real company or app (such as Spotify or Uber), and do not
                tell a story: state the task directly, as LeetCode does. The
                candidate implements one public method of class Solution that takes the parameters and returns the
                answer; the problem has no input reading or printing.
                parameterNames are the method's parameter names in order. Every input (examples and testInputs) has
                exactly one line per parameter, in LeetCode notation: an int as 9, a String as "abc", an int[] as
                [2,7,11,15], a String[] as ["a","b"], an int[][] as [[1,2],[3,4]], a char[][] as
                [["1","0"],["0","1"]]. Outputs use the same notation. Use only these parameter types and long,
                boolean, double and List<Integer>.
                starterCode is class Solution with the method's signature and a body with only a TODO comment and a
                placeholder return value, so it compiles.
                referenceSolution is the same class with the method fully and correctly implemented, efficient enough
                for the constraints.
                harness is public class Main: its main method reads each parameter in order with the Judge helper,
                calls new Solution() and the method, and prints the returned value with Judge.print. Judge is
                provided by the server and needs no import:
                %s
                examples are 2-3 small inputs with their outputs. constraints list the limits of every parameter, one
                per line, such as 1 <= nums.length <= 10^4.
                testInputs are 6-8 different small inputs (at most 10 short lines each) in the same format, including
                edge cases such as the smallest input.
                Inputs only: the expected outputs are computed by running referenceSolution.

                Plan (follow it exactly):
                %s""".formatted(seniority.label(), seniority.description(), seniority.codingGuidance(),
                AssessmentSchema.CODING_QUESTIONS, JudgeProgram.describe().strip(), plan.describeCoding());
    }

    private static String shorten(String text) {
        String oneLine = text == null ? "" : text.strip().replaceAll("\\s+", " ");
        return oneLine.length() <= 160 ? oneLine : oneLine.substring(0, 157) + "...";
    }

    private static List<Integer> indexes(List<Slot> slots) {
        return slots.stream().map(Slot::index).toList();
    }

    private static boolean hasSize(List<?> list, int size) {
        return list != null && list.size() == size;
    }

    /**
     * Interleaves the groups so the same kind of question never comes twice in a row, starting with a short one:
     * code, story, concept, story, code, story, ...
     */
    static List<LlmMultipleChoice> mixQuestions(List<LlmStoryQuestion> stories, List<LlmCodeQuestion> code,
                                                List<LlmConceptQuestion> concept) {
        return mix(stories.stream().map(LlmStoryQuestion::toMultipleChoice).toList(),
                code.stream().map(LlmCodeQuestion::toMultipleChoice).toList(),
                concept.stream().map(LlmConceptQuestion::toMultipleChoice).toList());
    }

    static List<LlmMultipleChoice> mix(List<LlmMultipleChoice> stories, List<LlmMultipleChoice> code,
                                       List<LlmMultipleChoice> concept) {
        return GeneratedAssessment.interleave(stories, code, concept);
    }

    /** The snippet without markdown fences or surrounding blank lines; null when there is no code. */
    static String cleanCode(String code) {
        if (code == null) {
            return null;
        }
        // Double-escaped JSON gives one long line with literal \n sequences instead of line breaks.
        if (!code.contains("\n") && code.contains("\\n")) {
            code = code.replace("\\n", "\n").replace("\\t", "\t");
        }
        List<String> lines = new ArrayList<>(code.stripTrailing().lines().toList());
        lines.removeIf(line -> line.strip().startsWith("```"));
        String cleaned = String.join("\n", lines).stripTrailing();
        // Drop leading blank lines but keep the indentation of the first code line.
        cleaned = cleaned.replaceFirst("^(\\s*\\n)+", "");
        return cleaned.isBlank() ? null : cleaned;
    }

    /**
     * Builds the hidden tests by running the reference solution (with its harness) on every input: its output is the
     * expected output, which is more reliable than outputs the model works out in its head. Inputs the reference
     * fails on are dropped. The example outputs are corrected the same way.
     */
    GeneratedAssessment.CodingQuestion toCodingQuestion(LlmCodingQuestion q, String difficulty) {
        String reference = cleanCode(q.referenceSolution());
        String harness = cleanCode(q.harness());
        List<LlmExample> modelExamples = q.examples() == null ? List.of() : q.examples().stream()
                .filter(e -> e != null && e.input() != null && !e.input().isBlank())
                .toList();
        List<String> inputs = distinctInputs(modelExamples.stream().map(LlmExample::input).toList(), q.testInputs());
        List<CodeRunner.RunResult> runs = runReference(reference, harness, inputs);

        // The reference's output for each input it ran correctly, by normalized input.
        Map<String, String> outputs = new LinkedHashMap<>();
        List<GeneratedAssessment.TestCase> built = new ArrayList<>();
        for (int i = 0; i < runs.size(); i++) {
            CodeRunner.RunResult run = runs.get(i);
            String output = CodeRunner.normalizeOutput(run.output());
            if (run.status() != CodeRunner.Status.OK || output.isEmpty()) {
                continue;
            }
            built.add(new GeneratedAssessment.TestCase(inputs.get(i), output));
            outputs.put(CodeRunner.normalizeOutput(inputs.get(i)), output);
        }

        List<GeneratedAssessment.Example> examples = new ArrayList<>();
        for (LlmExample example : modelExamples) {
            String output = outputs.get(CodeRunner.normalizeOutput(example.input()));
            if (output == null) {
                continue;
            }
            if (!output.equals(CodeRunner.normalizeOutput(example.output()))) {
                log.info("Example output corrected from the reference solution");
            }
            examples.add(new GeneratedAssessment.Example(example.input().strip(), output));
        }
        if (examples.isEmpty()) {
            // Nothing could be checked: show the model's examples rather than none.
            modelExamples.forEach(e -> examples.add(new GeneratedAssessment.Example(e.input().strip(),
                    e.output() == null ? "" : e.output().strip())));
        }

        // All-identical outputs (e.g. always 0) would let a placeholder solution pass every test.
        long distinctOutputs = built.stream().map(GeneratedAssessment.TestCase::expectedOutput).distinct().count();
        List<GeneratedAssessment.TestCase> tests = List.of();
        if (built.size() >= MIN_TESTS && distinctOutputs >= 2) {
            tests = List.copyOf(built);
        } else if (!runs.isEmpty()) {
            log.warn("Only {} usable tests ({} distinct outputs) from {} inputs: the coding answer is graded "
                    + "by AI review only", built.size(), distinctOutputs, inputs.size());
        }
        List<String> parameterNames = q.parameterNames() == null ? List.of()
                : q.parameterNames().stream().filter(n -> n != null && !n.isBlank()).map(String::strip).toList();
        // Only the text the candidate reads: the code and its outputs must stay exactly as they ran.
        return new GeneratedAssessment.CodingQuestion(RealNames.replace(q.title()), difficulty,
                RealNames.replace(q.description()), parameterNames,
                List.copyOf(examples), q.constraints(), cleanCode(q.starterCode()), harness, reference, tests);
    }

    /** The reference solution's result for each input, or an empty list (logged) when it cannot be run. */
    private List<CodeRunner.RunResult> runReference(String reference, String harness, List<String> inputs) {
        if (!codeRunner.isAvailable()) {
            log.warn("No Java compiler (the app runs on a JRE): the coding answer is graded by AI review only");
            return List.of();
        }
        if (reference == null || harness == null) {
            log.warn("The model wrote no reference solution or harness: the coding answer is graded by AI review only");
            return List.of();
        }
        Optional<String> blocked = SourceGuard.violation(reference).or(() -> SourceGuard.violation(harness));
        if (blocked.isPresent()) {
            log.warn("The reference solution or harness uses a blocked API ({}), so the coding answer is graded by "
                    + "AI review only", blocked.get());
            return List.of();
        }
        try {
            CodeRunner.Execution execution = codeRunner.execute(JudgeProgram.assemble(reference, harness), inputs);
            if (execution.compiled()) {
                return execution.runs();
            }
            log.warn("The reference solution does not compile, so the coding answer is graded by AI review only:\n{}",
                    execution.compileError());
        } catch (RuntimeException e) {
            // No stage follows this one, so an interrupted run is the last chance to notice a cancel.
            GenerationCancelledException.throwIfInterrupted();
            log.warn("Could not run the reference solution: the coding answer is graded by AI review only", e);
        }
        return List.of();
    }

    /** The examples first, then the test inputs, without duplicates. */
    private static List<String> distinctInputs(List<String> exampleInputs, List<String> testInputs) {
        Map<String, String> byNormalized = new LinkedHashMap<>();
        for (List<String> group : Arrays.asList(exampleInputs, testInputs)) {
            if (group == null) {
                continue;
            }
            for (String input : group) {
                if (input != null && !input.isBlank()) {
                    byNormalized.putIfAbsent(CodeRunner.normalizeOutput(input), input.strip());
                }
            }
        }
        return List.copyOf(byNormalized.values());
    }

    /** Shuffles each question's answers, so the correct position is random and always matches the answer text. */
    static List<GeneratedAssessment.MultipleChoiceQuestion> shuffleOptions(List<LlmMultipleChoice> questions) {
        return questions.stream()
                .map(q -> {
                    List<String> options = new ArrayList<>();
                    q.wrongAnswers().forEach(wrong -> options.add(wrong.answer()));
                    options.add(q.correctAnswer());
                    Collections.shuffle(options);
                    return new GeneratedAssessment.MultipleChoiceQuestion(q.topic(), q.scenario(), q.code(),
                            q.question(), List.copyOf(options), options.indexOf(q.correctAnswer()),
                            q.explanation());
                })
                .toList();
    }

    /**
     * The JSON shape of the multiple-choice call; must stay in sync with {@link AssessmentSchema#multipleChoice}.
     * A group that was not asked for is null.
     */
    record LlmMultipleChoiceSet(
            List<LlmStoryQuestion> storyQuestions,
            List<LlmCodeQuestion> codeQuestions,
            List<LlmConceptQuestion> conceptQuestions
    ) {
    }

    /** The JSON shape of the coding call; must stay in sync with {@link AssessmentSchema#coding}. */
    record LlmCodingSet(List<LlmCodingQuestion> codingQuestions) {
    }

    /** A wrong answer and the misconception that leads to it; the mistake only steers the model. */
    record LlmWrongAnswer(String mistake, String answer) {
    }

    /** {@code code} is empty when the story has no code; {@code kind} is checked, not stored. */
    record LlmStoryQuestion(
            String topic,
            String kind,
            LlmStory scenario,
            String code,
            String question,
            String answerFormat,
            String explanation,
            String correctAnswer,
            List<LlmWrongAnswer> wrongAnswers
    ) {
        LlmMultipleChoice toMultipleChoice() {
            return new LlmMultipleChoice(AssessmentSchema.canonicalTopic(topic), kind, LlmStory.text(scenario),
                    cleanCode(code), question, correctAnswer, wrongAnswers, explanation);
        }
    }

    /** {@code kind} steers the model and is checked (see {@link QuestionKinds}); it is not stored. */
    record LlmCodeQuestion(
            String topic,
            String kind,
            String code,
            String question,
            String answerFormat,
            String explanation,
            String correctAnswer,
            List<LlmWrongAnswer> wrongAnswers
    ) {
        LlmMultipleChoice toMultipleChoice() {
            return new LlmMultipleChoice(AssessmentSchema.canonicalTopic(topic), kind, null, cleanCode(code),
                    question, correctAnswer, wrongAnswers, explanation);
        }
    }

    /** {@code kind} steers the model and is checked (see {@link QuestionKinds}); it is not stored. */
    record LlmConceptQuestion(
            String topic,
            String kind,
            String question,
            String answerFormat,
            String explanation,
            String correctAnswer,
            List<LlmWrongAnswer> wrongAnswers
    ) {
        LlmMultipleChoice toMultipleChoice() {
            return new LlmMultipleChoice(AssessmentSchema.canonicalTopic(topic), kind, null, null, question,
                    correctAnswer, wrongAnswers, explanation);
        }
    }

    /** A story written as three paragraphs, so the model cannot skip any part of it. */
    record LlmStory(String setting, String situation, String details) {

        /** The paragraphs joined with blank lines; the page keeps the line breaks. */
        static String text(LlmStory story) {
            if (story == null) {
                return null;
            }
            return Stream.of(story.setting(), story.situation(), story.details())
                    .filter(paragraph -> paragraph != null && !paragraph.isBlank())
                    .map(String::strip)
                    .collect(Collectors.joining("\n\n"));
        }
    }

    record LlmCodingQuestion(
            String title,
            String description,
            List<String> parameterNames,
            List<LlmExample> examples,
            String constraints,
            String starterCode,
            String referenceSolution,
            String harness,
            List<String> testInputs
    ) {
    }

    record LlmExample(String input, String output) {
    }

    /**
     * A multiple-choice question from any group; {@code scenario} (the joined story) and {@code code} may be null.
     * {@code kind} is the kind of question the model wrote (see {@link QuestionKinds}).
     */
    record LlmMultipleChoice(
            String topic,
            String kind,
            String scenario,
            String code,
            String question,
            String correctAnswer,
            List<LlmWrongAnswer> wrongAnswers,
            String explanation
    ) {
    }

    /** The three groups of multiple-choice questions, in the order the model writes them. */
    enum Group {
        STORY("storyQuestions"), CODE("codeQuestions"), CONCEPT("conceptQuestions");

        final String field;

        Group(String field) {
            this.field = field;
        }
    }

    /** One multiple-choice question's place: its group and its 0-based index there. Sorted by group, then index. */
    record Slot(Group group, int index) implements Comparable<Slot> {

        @Override
        public int compareTo(Slot other) {
            return group != other.group ? group.compareTo(other.group) : Integer.compare(index, other.index);
        }

        @Override
        public String toString() {
            return group.field + " " + (index + 1);
        }
    }

    /** The multiple-choice questions by group, so single questions can be replaced before they are mixed. */
    static final class MultipleChoiceSet {

        /** A missing question: the rule checks send it to the rewrite. */
        private static final LlmMultipleChoice EMPTY =
                new LlmMultipleChoice(null, null, null, null, null, null, List.of(), null);

        private final Map<Group, List<LlmMultipleChoice>> questions = new EnumMap<>(Group.class);

        static MultipleChoiceSet of(LlmMultipleChoiceSet output) {
            MultipleChoiceSet set = new MultipleChoiceSet();
            set.questions.put(Group.STORY, convert(output.storyQuestions(), LlmStoryQuestion::toMultipleChoice));
            set.questions.put(Group.CODE, convert(output.codeQuestions(), LlmCodeQuestion::toMultipleChoice));
            set.questions.put(Group.CONCEPT, convert(output.conceptQuestions(), LlmConceptQuestion::toMultipleChoice));
            return set;
        }

        private static <T> List<LlmMultipleChoice> convert(List<T> group, Function<T, LlmMultipleChoice> toQuestion) {
            List<LlmMultipleChoice> converted = new ArrayList<>();
            if (group != null) {
                group.forEach(q -> converted.add(q == null ? EMPTY : toQuestion.apply(q)));
            }
            return converted;
        }

        /** Every question's place, in group order. */
        List<Slot> slots() {
            List<Slot> slots = new ArrayList<>();
            questions.forEach((group, list) -> {
                for (int i = 0; i < list.size(); i++) {
                    slots.add(new Slot(group, i));
                }
            });
            return slots;
        }

        List<LlmMultipleChoice> group(Group group) {
            return questions.get(group);
        }

        LlmMultipleChoice get(Slot slot) {
            return questions.get(slot.group()).get(slot.index());
        }

        void set(Slot slot, LlmMultipleChoice question) {
            questions.get(slot.group()).set(slot.index(), question);
        }

        /** The questions in the order they are shown (see {@link #mix}). */
        List<LlmMultipleChoice> mixed() {
            return mix(questions.get(Group.STORY), questions.get(Group.CODE), questions.get(Group.CONCEPT));
        }
    }
}

