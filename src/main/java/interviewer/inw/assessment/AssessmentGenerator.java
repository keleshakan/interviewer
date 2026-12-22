package interviewer.inw.assessment;

import interviewer.inw.grading.CodeRunner;
import interviewer.inw.llm.LlmClient;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Generates assessments with the LLM (Claude): the multiple-choice questions, the code review question and the design
 * question in separate calls, with checks and rewrites of the multiple-choice questions in between.
 */
@Service
public class AssessmentGenerator {

    private static final String SYSTEM_PROMPT = """
            You are a senior technical interviewer writing a programming assessment for a Java developer candidate.
            Questions must be original, unambiguous and appropriate for the given seniority level.
            Respond only with JSON matching the required schema.
            """;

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

    /** The code review question: up to 120 lines of code (about 2,000 tokens) plus context and the issues. */
    static final int MAX_CODE_REVIEW_TOKENS = 6000;

    /** The design question: a scenario, a few requirements and a rubric of up to eight points. */
    static final int MAX_DESIGN_TOKENS = 3000;

    /**
     * A code review question needs at least this many planted issues that can be found in its code (see
     * {@link #toCodeReview}); with fewer the generation fails.
     */
    static final int MIN_REVIEW_ISSUES = 2;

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
     * Writes the multiple-choice questions in three parallel calls (stories, code, concepts) beside the code review
     * and design calls, then checks the merged ten questions (rules, then a blind review by the model) and rewrites
     * the flagged ones. Separate calls keep each prompt focused, give each part its own answer budget and shorten the
     * wait.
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
                parts.codeReview(), parts.design());
    }

    /**
     * The questions of each group that was written, ready for the candidate; a group that was not asked for is empty
     * (or null for the code review and the design question). Each group is shuffled and cleaned of real names on its
     * own, so the result of a group does not depend on the others.
     */
    record GeneratedParts(List<GeneratedAssessment.MultipleChoiceQuestion> stories,
                          List<GeneratedAssessment.MultipleChoiceQuestion> code,
                          List<GeneratedAssessment.MultipleChoiceQuestion> concepts,
                          GeneratedAssessment.CodeReviewQuestion codeReview,
                          GeneratedAssessment.DesignQuestion design) {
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
        boolean writesOpen = live.contains(AssessmentPart.REVIEW) || live.contains(AssessmentPart.DESIGN);

        try (GenerationParts parts = new GenerationParts(pool)) {
            // Before any call, so a job cancelled while queued spends no quota.
            progress.stage(writesChoices ? GenerationStage.WRITING_QUESTIONS : GenerationStage.WRITING_OPEN_QUESTIONS);
            // The code review call goes first: it is the slowest to finish, and the shorter parts then wait for a slot.
            GenerationParts.Part<GeneratedAssessment.CodeReviewQuestion> review = live.contains(AssessmentPart.REVIEW)
                    ? parts.start("code review", () -> writeCodeReview(seniority, plan)) : null;
            GenerationParts.Part<GeneratedAssessment.DesignQuestion> design = live.contains(AssessmentPart.DESIGN)
                    ? parts.start("design", () -> writeDesign(seniority, plan)) : null;
            GenerationParts.Part<LlmMultipleChoiceSet> stories = live.contains(AssessmentPart.STORY)
                    ? parts.start("stories", () -> writeGroup(seniority, plan, Group.STORY)) : null;
            GenerationParts.Part<LlmMultipleChoiceSet> code = live.contains(AssessmentPart.CODE)
                    ? parts.start("code", () -> writeGroup(seniority, plan, Group.CODE)) : null;
            GenerationParts.Part<LlmMultipleChoiceSet> concepts = live.contains(AssessmentPart.CONCEPT)
                    ? parts.start("concepts", () -> writeGroup(seniority, plan, Group.CONCEPT)) : null;
            // A failure of the review or design part also ends this wait.
            parts.awaitAll(Stream.of(stories, code, concepts).filter(Objects::nonNull)
                    .toArray(GenerationParts.Part<?>[]::new));

            // Only this thread reports stages; the review and design parts are checked at every stage boundary.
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

            if (writesOpen) {
                // Normally already finished, so this stage flashes by. Reported already when nothing else is live.
                if (writesChoices) {
                    checked.stage(GenerationStage.WRITING_OPEN_QUESTIONS);
                }
                parts.awaitAll(Stream.of(review, design).filter(Objects::nonNull)
                        .toArray(GenerationParts.Part<?>[]::new));
            }
            return new GeneratedParts(storyQuestions, codeQuestions, conceptQuestions,
                    review == null ? null : review.get(), design == null ? null : design.get());
        }
    }

    /** Whether the blind review is on; the question bank refuses to run without it (unreviewed is not checked). */
    public boolean isReviewEnabled() {
        return reviewEnabled;
    }

    /**
     * Writes one group of multiple-choice questions for the question bank (3 story, 3 code or 4 concept questions)
     * and returns only the ones that came out clean, never rewriting. Runs on the calling thread, one model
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
        if (!reviewEnabled) {
            throw new IllegalStateException("The question bank needs assessment.review.enabled=true.");
        }
        try {
            return multipleChoiceBatch(seniority, kind, plan, progress);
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
            return new GeneratedBatch(seniority, kind, slots.size(), List.of(), true);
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
        return new GeneratedBatch(seniority, kind, slots.size(), List.copyOf(clean), false);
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
     * The code review question. Runs on a worker thread and never reports progress. Issues whose location cannot be
     * found in the code are dropped (see {@link #toCodeReview}).
     */
    GeneratedAssessment.CodeReviewQuestion writeCodeReview(Seniority seniority, QuestionPlan plan) {
        LlmCodeReview output = llmClient.chatRetryingCutOff(new LlmClient.Prompt(SYSTEM_PROMPT,
                codeReviewPrompt(seniority, plan), "code_review_question",
                AssessmentSchema.codeReview(seniority.codeReviewIssues()), MAX_CODE_REVIEW_TOKENS),
                LlmCodeReview.class);
        return toCodeReview(output);
    }

    /** The design question. Runs on a worker thread and never reports progress. */
    GeneratedAssessment.DesignQuestion writeDesign(Seniority seniority, QuestionPlan plan) {
        LlmDesign output = llmClient.chatRetryingCutOff(new LlmClient.Prompt(SYSTEM_PROMPT,
                designPrompt(seniority, plan), "design_question", AssessmentSchema.design(), MAX_DESIGN_TOKENS),
                LlmDesign.class);
        return toDesign(output);
    }

    /**
     * Checks the model's code review question and turns it into the stored form. An issue counts only when its
     * location (a method or field name) appears in the code, so the candidate can actually find it; at least
     * {@link #MIN_REVIEW_ISSUES} must remain.
     *
     * @throws AssessmentGenerationException when the question is incomplete, too long or has too few findable issues
     */
    static GeneratedAssessment.CodeReviewQuestion toCodeReview(LlmCodeReview q) {
        String code = q == null ? null : cleanCode(q.code());
        if (q == null || code == null || isBlank(q.title()) || q.issues() == null) {
            throw new AssessmentGenerationException("The model returned an incomplete assessment. Please try again.");
        }
        List<String> problems = new ArrayList<>();
        MultipleChoiceChecks.checkLength(problems, "the title", q.title(), AssessmentSchema.MAX_SHORT);
        MultipleChoiceChecks.checkLength(problems, "the context", q.context(), AssessmentSchema.MAX_TEXT);
        MultipleChoiceChecks.checkLength(problems, "the code", code, AssessmentSchema.MAX_REVIEW_CODE);
        List<GeneratedAssessment.ReviewIssue> issues = new ArrayList<>();
        for (LlmReviewIssue issue : q.issues()) {
            if (issue == null || isBlank(issue.description()) || isBlank(issue.location())) {
                continue;
            }
            MultipleChoiceChecks.checkLength(problems, "an issue", issue.description(), AssessmentSchema.MAX_TEXT);
            MultipleChoiceChecks.checkLength(problems, "a fix", issue.fix(), AssessmentSchema.MAX_TEXT);
            String location = issue.location().strip();
            if (!code.contains(location)) {
                log.info("Dropping a planted issue whose location \"{}\" is not in the code", shorten(location));
                continue;
            }
            String category = AssessmentSchema.ISSUE_CATEGORIES.contains(issue.category()) ? issue.category() : "BUG";
            issues.add(new GeneratedAssessment.ReviewIssue(category, location, issue.description().strip(),
                    issue.fix() == null ? "" : issue.fix().strip(), softText(issue.promptGap(),
                    AssessmentSchema.MAX_PROMPT_GAP)));
        }
        if (!problems.isEmpty()) {
            log.warn("The code review question breaks the length limits: {}", String.join("; ", problems));
            throw new AssessmentGenerationException("The model returned a malformed question. Please try again.");
        }
        if (issues.size() < MIN_REVIEW_ISSUES) {
            log.warn("Only {} planted issues of the code review question can be found in its code", issues.size());
            throw new AssessmentGenerationException("The model returned a malformed question. Please try again.");
        }
        // Only the text the candidate reads gets invented names: the code must stay as the issues describe it.
        return new GeneratedAssessment.CodeReviewQuestion(AssessmentSchema.canonicalTopic(q.topic()),
                RealNames.replace(q.title().strip()), RealNames.replace(orEmptyText(q.context()).strip()), code,
                List.copyOf(issues), RealNames.replace(orEmptyText(softText(q.aiPrompt(),
                AssessmentSchema.MAX_AI_PROMPT))));
    }

    /**
     * The stripped text of a soft field, or null when it is missing; a too long one is cut, never a reason to drop the
     * question, because the candidate can review the code without it.
     */
    private static String softText(String text, int max) {
        if (isBlank(text)) {
            return null;
        }
        String stripped = text.strip();
        return RealNames.replace(stripped.length() > max ? stripped.substring(0, max).stripTrailing() : stripped);
    }

    /**
     * Checks the model's design question and turns it into the stored form.
     *
     * @throws AssessmentGenerationException when the question is incomplete, too long or has too small a rubric
     */
    static GeneratedAssessment.DesignQuestion toDesign(LlmDesign q) {
        if (q == null || isBlank(q.title()) || isBlank(q.scenario()) || q.rubric() == null) {
            throw new AssessmentGenerationException("The model returned an incomplete assessment. Please try again.");
        }
        List<String> problems = new ArrayList<>();
        MultipleChoiceChecks.checkLength(problems, "the title", q.title(), AssessmentSchema.MAX_SHORT);
        MultipleChoiceChecks.checkLength(problems, "the scenario", q.scenario(), AssessmentSchema.MAX_TEXT);
        List<String> requirements = new ArrayList<>();
        for (String requirement : q.requirements() == null ? List.<String>of() : q.requirements()) {
            if (!isBlank(requirement)) {
                MultipleChoiceChecks.checkLength(problems, "a requirement", requirement, AssessmentSchema.MAX_SHORT);
                requirements.add(RealNames.replace(requirement.strip()));
            }
        }
        List<GeneratedAssessment.RubricItem> rubric = new ArrayList<>();
        for (LlmRubricItem item : q.rubric()) {
            if (item == null || isBlank(item.point())) {
                continue;
            }
            MultipleChoiceChecks.checkLength(problems, "a rubric point", item.point(), AssessmentSchema.MAX_SHORT);
            int weight = item.weight() == null ? 2
                    : Math.max(1, Math.min(AssessmentSchema.MAX_RUBRIC_WEIGHT, item.weight()));
            rubric.add(new GeneratedAssessment.RubricItem(RealNames.replace(item.point().strip()), weight));
        }
        if (!problems.isEmpty()) {
            log.warn("The design question breaks the length limits: {}", String.join("; ", problems));
            throw new AssessmentGenerationException("The model returned a malformed question. Please try again.");
        }
        if (rubric.size() < AssessmentSchema.MIN_RUBRIC_ITEMS) {
            log.warn("The design question has only {} rubric points", rubric.size());
            throw new AssessmentGenerationException("The model returned a malformed question. Please try again.");
        }
        return new GeneratedAssessment.DesignQuestion(AssessmentSchema.canonicalTopic(q.topic()),
                RealNames.replace(q.title().strip()), RealNames.replace(q.scenario().strip()),
                List.copyOf(requirements), List.copyOf(rubric));
    }

    /** The prompt for the code review question. */
    static String codeReviewPrompt(Seniority seniority, QuestionPlan plan) {
        return """
                Write a code review question for a programming assessment for a %s Java developer (%s)

                The candidate reads realistic code that an AI coding assistant produced for a developer's request and
                writes a review: the problems they find and how to fix them. This tests what a developer does most
                today: reading, judging and correcting code they did not write. The code looks like fluent assistant
                output: complete, tidy and plausible, and it compiles. First write aiPrompt: the short, realistic and
                slightly under-specified request the developer gave the assistant (one to three sentences, naming the
                stack). Each issue also gets a promptGap: one sentence on what the request should have said to prevent
                it. Issue categories: besides the usual ones, API_MISUSE is a real API used in a way that looks right
                but behaves differently (wrong parameter order or unit, a shared non-thread-safe object, a duplicate
                key in Collectors.toMap, List.of immutability, @Transactional self-invocation, YYYY instead of yyyy),
                and EDGE_CASE is null, empty, overflow, time zone, off-by-one or partial failure. Never use a method
                that does not exist: it would not compile and would give the issue away.

                Size and issues for this level:
                %s
                Plant exactly %d issues, each in a different method or field, of different categories where possible.
                Write the issues first, then the code that contains them. The code must otherwise look like normal,
                working production code: sensible names, no comment that hints at an issue, nothing that is obviously
                planted. Every issue must be a real problem a senior reviewer would raise, not a matter of taste, and
                its location must name the method or field exactly as it is spelled in the code.
                Use Java 21 and, where it fits the level, Spring Boot and JPA. Never name a real company, app or brand;
                invent names instead.
                %s
                """.formatted(seniority.label(), seniority.description(), seniority.codeReviewGuidance(),
                seniority.codeReviewIssues(), plan.codeReview() == null ? "" : plan.codeReview().describe());
    }

    /** The prompt for the architecture design question. */
    static String designPrompt(Seniority seniority, QuestionPlan plan) {
        return """
                Write an architecture design question for a programming assessment for a %s Java developer (%s)

                The candidate answers in free text: the components, the data model, the API, how the design handles
                failures and load, and the trade-offs of their choices. There is no single right answer, so the
                rubric lists what a strong answer covers or decides; it is used for grading and never shown before.

                Size for this level:
                %s
                The scenario states the numbers and constraints that make the important decisions necessary. The
                requirements are what the system must do and the constraints it must meet. Every rubric point is
                concrete and checkable in an answer (not "good design" but "keeps the order and the outbox event in
                one transaction"), and together the points cover the decisions that matter most for this scenario.
                Never name a real company, app or brand; invent names instead. Real technologies (PostgreSQL, Kafka,
                Redis) are fine.
                %s
                """.formatted(seniority.label(), seniority.description(), seniority.designGuidance(),
                plan.design() == null ? "" : plan.design().describe());
    }

    private static boolean isBlank(String text) {
        return text == null || text.isBlank();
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

    /** The JSON shape of the code review call; must stay in sync with {@link AssessmentSchema#codeReview}. */
    record LlmCodeReview(String topic, String title, String context, List<LlmReviewIssue> issues, String code,
                         String aiPrompt) {

        /** A reply without the soft aiPrompt field. */
        LlmCodeReview(String topic, String title, String context, List<LlmReviewIssue> issues, String code) {
            this(topic, title, context, issues, code, null);
        }
    }

    record LlmReviewIssue(String category, String location, String description, String fix, String promptGap) {

        /** An issue without the soft promptGap field. */
        LlmReviewIssue(String category, String location, String description, String fix) {
            this(category, location, description, fix, null);
        }
    }

    /** The JSON shape of the design call; must stay in sync with {@link AssessmentSchema#design}. */
    record LlmDesign(String topic, String title, String scenario, List<String> requirements,
                     List<LlmRubricItem> rubric) {
    }

    record LlmRubricItem(String point, Integer weight) {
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

