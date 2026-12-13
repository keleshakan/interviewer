package interviewer.inw.assessment;

import interviewer.inw.grading.CodeRunner;
import interviewer.inw.grading.JudgeProgram;
import interviewer.inw.llm.LlmClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Generates assessments with the LLM (LM Studio by default): the multiple-choice questions and the coding questions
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
     * The most tokens the model may write in one call. The multiple-choice questions are about 3,500-4,500 tokens and
     * the two coding questions about 1,500-2,500; the limit leaves room for that but stops a model that is stuck
     * repeating itself after a few minutes. Prompt plus limit must fit the context length set in LM Studio (8192 or
     * more).
     */
    static final int MAX_ANSWER_TOKENS = 6000;

    /** At most this many multiple-choice questions are rewritten, so a bad review cannot double the waiting time. */
    static final int MAX_REWRITES = 4;

    private static final Logger log = LoggerFactory.getLogger(AssessmentGenerator.class);

    private final LlmClient llmClient;
    private final CodeRunner codeRunner;
    private final QuestionReviewer reviewer;
    private final boolean reviewEnabled;

    /**
     * @param reviewEnabled let the model solve the questions blind and rewrite the ones it flags (about one more
     *                      minute on a local model); the rule checks of {@link MultipleChoiceChecks} always run
     */
    public AssessmentGenerator(LlmClient llmClient, CodeRunner codeRunner,
                               @Value("${assessment.review.enabled:true}") boolean reviewEnabled) {
        this.llmClient = llmClient;
        this.codeRunner = codeRunner;
        this.reviewer = new QuestionReviewer(llmClient);
        this.reviewEnabled = reviewEnabled;
    }

    /**
     * Writes the multiple-choice questions, checks them (rules, then a blind review by the model) and rewrites the
     * flagged ones, then writes the coding questions in a second call. Two calls keep each prompt focused and give
     * each part the full answer budget.
     */
    public GeneratedAssessment generate(Seniority seniority) {
        QuestionPlan plan = QuestionPlan.random(seniority, ThreadLocalRandom.current());
        log.debug("Question plan:\n{}", plan.describe());

        // Low temperature: factual accuracy matters more than variety here (the plan provides the variety).
        LlmMultipleChoiceSet output = llmClient.chat(new LlmClient.Prompt(SYSTEM_PROMPT,
                multipleChoicePrompt(seniority, AssessmentSchema.STORY_QUESTIONS, AssessmentSchema.CODE_QUESTIONS,
                        AssessmentSchema.CONCEPT_QUESTIONS, plan.describeMultipleChoice(), ""),
                "multiple_choice", AssessmentSchema.multipleChoice(AssessmentSchema.STORY_QUESTIONS,
                        AssessmentSchema.CODE_QUESTIONS, AssessmentSchema.CONCEPT_QUESTIONS),
                MAX_ANSWER_TOKENS, 0.3), LlmMultipleChoiceSet.class);
        // The schema should already guarantee this; checked anyway in case the server ignores response_format.
        if (!hasSize(output.storyQuestions(), AssessmentSchema.STORY_QUESTIONS)
                || !hasSize(output.codeQuestions(), AssessmentSchema.CODE_QUESTIONS)
                || !hasSize(output.conceptQuestions(), AssessmentSchema.CONCEPT_QUESTIONS)) {
            throw new AssessmentGenerationException("The model returned an incomplete assessment. Please try again.");
        }
        MultipleChoiceSet questions = MultipleChoiceSet.of(output);
        improve(seniority, plan, questions);

        return new GeneratedAssessment(shuffleOptions(questions.mixed()), writeCoding(seniority, plan));
    }

    /**
     * Checks every question and rewrites the ones that fail: first those that break a rule, then those the review
     * flags, at most {@link #MAX_REWRITES}. A question that still breaks a rule afterwards fails the assessment.
     */
    void improve(Seniority seniority, QuestionPlan plan, MultipleChoiceSet questions) {
        List<Slot> slots = questions.slots();
        Map<Slot, List<String>> toRewrite = new LinkedHashMap<>();
        for (Slot slot : slots) {
            List<String> problems = MultipleChoiceChecks.problems(questions.get(slot), slot.group() == Group.CODE);
            if (!problems.isEmpty()) {
                toRewrite.put(slot, problems);
            }
        }
        Set<Slot> broken = Set.copyOf(toRewrite.keySet());
        if (reviewEnabled) {
            List<List<String>> reviews = reviewer.review(seniority,
                    slots.stream().map(questions::get).toList(), ThreadLocalRandom.current());
            for (int i = 0; i < slots.size(); i++) {
                if (!reviews.get(i).isEmpty() && !toRewrite.containsKey(slots.get(i))) {
                    toRewrite.put(slots.get(i), reviews.get(i));
                }
            }
        }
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
            rewrite(seniority, plan, questions, chosen);
        }
        for (Slot slot : broken) {
            if (!MultipleChoiceChecks.problems(questions.get(slot), slot.group() == Group.CODE).isEmpty()) {
                throw new AssessmentGenerationException("The model returned a malformed question. Please try again.");
            }
        }
    }

    /** Asks for new versions of the given questions in one call; a new version is used only if it passes the rules. */
    private void rewrite(Seniority seniority, QuestionPlan plan, MultipleChoiceSet questions,
                         Map<Slot, List<String>> toRewrite) {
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
            output = llmClient.chat(new LlmClient.Prompt(SYSTEM_PROMPT,
                    multipleChoicePrompt(seniority, stories, code, concepts, planText, problems.toString()),
                    "multiple_choice", AssessmentSchema.multipleChoice(stories, code, concepts),
                    MAX_ANSWER_TOKENS, 0.3), LlmMultipleChoiceSet.class);
        } catch (RuntimeException e) {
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
                List<String> remaining = candidate == null ? List.of("it is missing")
                        : MultipleChoiceChecks.problems(candidate, group == Group.CODE);
                if (remaining.isEmpty()) {
                    questions.set(slot, candidate);
                    log.info("Rewrote {}", slot);
                } else {
                    log.info("The new version of {} is not used: {}", slot, String.join("; ", remaining));
                }
            }
        }
    }

    private List<GeneratedAssessment.CodingQuestion> writeCoding(Seniority seniority, QuestionPlan plan) {
        LlmCodingSet output = llmClient.chat(new LlmClient.Prompt(SYSTEM_PROMPT, codingPrompt(seniority, plan),
                "coding", AssessmentSchema.coding(AssessmentSchema.CODING_QUESTIONS), MAX_ANSWER_TOKENS, 0.3),
                LlmCodingSet.class);
        if (!hasSize(output.codingQuestions(), AssessmentSchema.CODING_QUESTIONS)
                || output.codingQuestions().stream().anyMatch(q -> q == null)) {
            throw new AssessmentGenerationException("The model returned an incomplete assessment. Please try again.");
        }
        List<GeneratedAssessment.CodingQuestion> coding = new ArrayList<>();
        for (int i = 0; i < AssessmentSchema.CODING_QUESTIONS; i++) {
            coding.add(toCodingQuestion(output.codingQuestions().get(i), plan.codingQuestions().get(i).difficulty()));
        }
        return List.copyOf(coding);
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
                    codeQuestions: exactly %d questions about a code snippet built around its planned theme, each of
                       its planned kind:
                       predict the output: "What does this code print?" Trace the code step by step and double-check
                       the printed result. If the result is not guaranteed (for example with threads), the correct
                       answer says so and why.
                       find the bug: the snippet has exactly one bug; "What is wrong with this code?"
                       choose the fix: the snippet does not work as intended; "Which change makes it work correctly?"
                       The code field always holds the complete snippet, as long and as difficult as the guidance for
                       this level says: real Java (or SQL for a database theme) with real line breaks, never a
                       description of code and never only a method name. The question refers to "this code" and does
                       not repeat it. Do not name the pitfall in the code, in comments or in the question.
                    """.formatted(code));
        }
        if (concepts > 0) {
            text.append("""
                    conceptQuestions: exactly %d short, direct questions without a story or code, each of its planned
                       kind:
                       concept check: "Which statement about ... is true?"
                       best practice: the correct way to do a common task in a stated situation
                       compare options: which of two APIs or approaches fits a stated requirement, and why
                    """.formatted(concepts));
        }
        text.append("""
                Answers, in every question (fill in the fields in this order):
                - answerFormat says what all four answers are, such as "the printed output", "the line with the
                  bug", "an HTTP status code" or "a statement about HashMap iteration order".
                - explanation works out the correct answer step by step (trace the code when there is code) before
                  you write it. It must not mention letters or positions: the answers are shuffled before they are
                  shown.
                - correctAnswer is the single correct answer.
                - Each of the 3 wrongAnswers starts from its mistake: a specific, common misconception about this
                  exact question. Its answer is what a candidate with that misconception would choose. A wrong answer
                  about another subject, or one nobody would choose, is not allowed.
                - All four answers answer this same question in the answerFormat and are about equally long and
                  detailed, so the correct one does not stand out.
                - Exactly one answer is correct beyond reasonable doubt; an expert must not be able to defend a wrong
                  answer. The question states every fact needed to answer it, such as the input data, the table
                  contents or the Java version. A best practice or compare options question states the concrete
                  situation and constraint that make only one answer right; never ask which option is "best", "most
                  appropriate" or "preferred" without them. Prefer questions about concrete behaviour (what happens,
                  what is printed, which status code is returned) over matters of taste.
                - Never write "all of the above", "none of the above" or "both" answers.
                """);
        if (stories > 0) {
            text.append("""
                    Storytelling: the story questions start with a scenario, a story addressed to the candidate as
                    "you", in three paragraphs: the setting, what happened, and the details to work with. Use the
                    setting, role and opening the plan gives each story, and never begin a story with "You are". Make
                    it vivid and concrete: named colleagues, service names, real numbers, times and error messages.
                    Never reuse a company name, a colleague's name or a sentence in another story. The story holds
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
                Two Sum or Valid Parentheses) and do not tell a story: state the task directly, as LeetCode does. The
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
        return alternate(alternate(code, concept), stories);
    }

    private static <T> List<T> alternate(List<T> first, List<T> second) {
        List<T> mixed = new ArrayList<>();
        for (int i = 0; i < Math.max(first.size(), second.size()); i++) {
            if (i < first.size()) {
                mixed.add(first.get(i));
            }
            if (i < second.size()) {
                mixed.add(second.get(i));
            }
        }
        return mixed;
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
        return new GeneratedAssessment.CodingQuestion(q.title(), difficulty, q.description(), parameterNames,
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
        try {
            CodeRunner.Execution execution = codeRunner.execute(JudgeProgram.assemble(reference, harness), inputs);
            if (execution.compiled()) {
                return execution.runs();
            }
            log.warn("The reference solution does not compile, so the coding answer is graded by AI review only:\n{}",
                    execution.compileError());
        } catch (RuntimeException e) {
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

    /**
     * Shuffles each question's answers, so the correct position is random and always matches the answer text. Each
     * wrong answer keeps its mistake as the option's note; the correct answer has none.
     */
    static List<GeneratedAssessment.MultipleChoiceQuestion> shuffleOptions(List<LlmMultipleChoice> questions) {
        return questions.stream()
                .map(q -> {
                    List<LlmWrongAnswer> answers = new ArrayList<>(q.wrongAnswers());
                    answers.add(new LlmWrongAnswer(null, q.correctAnswer()));
                    Collections.shuffle(answers);
                    List<String> options = answers.stream().map(LlmWrongAnswer::answer).toList();
                    // Not toList(): its list rejects null, the note of the correct answer.
                    List<String> notes = new ArrayList<>();
                    answers.forEach(answer -> notes.add(blankToNull(answer.mistake())));
                    return new GeneratedAssessment.MultipleChoiceQuestion(q.topic(), q.scenario(), q.code(),
                            q.question(), options, options.indexOf(q.correctAnswer()), q.explanation(),
                            Collections.unmodifiableList(notes));
                })
                .toList();
    }

    private static String blankToNull(String text) {
        return text == null || text.isBlank() ? null : text.strip();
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

    /** A wrong answer and the misconception that leads to it (the note shown after submitting). */
    record LlmWrongAnswer(String mistake, String answer) {
    }

    /** {@code code} is empty when the story has no code. */
    record LlmStoryQuestion(
            String topic,
            LlmStory scenario,
            String code,
            String question,
            String answerFormat,
            String explanation,
            String correctAnswer,
            List<LlmWrongAnswer> wrongAnswers
    ) {
        LlmMultipleChoice toMultipleChoice() {
            return new LlmMultipleChoice(topic, LlmStory.text(scenario), cleanCode(code), question, correctAnswer,
                    wrongAnswers, explanation);
        }
    }

    /** {@code kind} only steers the model (see {@link QuestionPlan}); it is not stored. */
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
            return new LlmMultipleChoice(topic, null, cleanCode(code), question, correctAnswer, wrongAnswers,
                    explanation);
        }
    }

    /** {@code kind} only steers the model (see {@link QuestionPlan}); it is not stored. */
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
            return new LlmMultipleChoice(topic, null, null, question, correctAnswer, wrongAnswers, explanation);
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

    /** A multiple-choice question from any group; {@code scenario} (the joined story) and {@code code} may be null. */
    record LlmMultipleChoice(
            String topic,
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
                new LlmMultipleChoice(null, null, null, null, null, List.of(), null);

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

