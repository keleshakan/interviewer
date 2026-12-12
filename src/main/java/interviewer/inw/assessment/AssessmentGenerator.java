package interviewer.inw.assessment;

import interviewer.inw.grading.CodeRunner;
import interviewer.inw.grading.JudgeProgram;
import interviewer.inw.llm.LlmClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Generates assessments with the LLM (LM Studio by default). */
@Service
public class AssessmentGenerator {

    private static final String SYSTEM_PROMPT = """
            You are a senior technical interviewer writing a programming assessment for a Java developer candidate.
            Questions must be original, unambiguous and appropriate for the given seniority level.
            Respond only with JSON matching the required schema.
            """;

    /** With fewer working tests than this, the coding answer is graded by the AI review only. */
    static final int MIN_TESTS = 3;

    /** The most tokens the model may write for one assessment (see the comment in {@link #generate}). */
    static final int MAX_ANSWER_TOKENS = 6000;

    private static final Logger log = LoggerFactory.getLogger(AssessmentGenerator.class);

    private final LlmClient llmClient;
    private final CodeRunner codeRunner;

    public AssessmentGenerator(LlmClient llmClient, CodeRunner codeRunner) {
        this.llmClient = llmClient;
        this.codeRunner = codeRunner;
    }

    public GeneratedAssessment generate(Seniority seniority) {
        QuestionPlan plan = QuestionPlan.random(seniority, ThreadLocalRandom.current());
        String userPrompt = """
                Create a programming assessment for a %s Java developer (%s)

                Difficulty for this level:
                %s
                It must contain 10 multiple-choice questions in three groups, then %d coding questions.
                Each multiple-choice question is on the topic the plan below gives it.
                1. storyQuestions: exactly %d questions that start with a story (see Storytelling below).
                   The question asks something that can only be answered by reasoning about its story.
                   When the story involves code, the code field holds it; otherwise code is an empty string.
                2. codeQuestions: exactly %d questions about a code snippet built around its planned theme,
                   each of its planned kind:
                   predict the output: "What does this code print?" Trace the code step by step and double-check
                   the printed result. If the result is not guaranteed (for example with threads), the correct
                   answer says so and why.
                   find the bug: the snippet has exactly one bug; "What is wrong with this code?"
                   choose the fix: the snippet does not work as intended; "Which change makes it work correctly?"
                   The code field always holds the complete snippet, as long and as difficult as the guidance for
                   this level says: real Java (or SQL for a database theme) with real line breaks, never a
                   description of code and never only a method name. The question refers to "this code" and does
                   not repeat it. Do not name the pitfall in the code, in comments or in the question.
                3. conceptQuestions: exactly %d short, direct questions without a story or code, each of its
                   planned kind:
                   concept check: "Which statement about ... is true?"
                   best practice: the correct way to do a common task in a stated situation
                   compare options: which of two APIs or approaches fits a stated requirement, and why
                In every group, correctAnswer is the single correct answer and wrongAnswers are 3 plausible
                but definitely incorrect answers. Double-check that correctAnswer really is correct.
                Exactly one answer must be correct beyond reasonable doubt; an expert must not be able to defend a
                wrong answer. A best practice or compare options question states the concrete situation and
                constraint that make only one answer right; never ask which option is "best", "most appropriate"
                or "preferred" without them. Prefer questions about concrete behaviour (what happens, what is
                printed, which status code is returned) over matters of taste.
                The explanation must justify correctAnswer for this same question and must not mention
                letters or positions, because the answers are shuffled before they are shown.
                4. codingQuestions: exactly %d original LeetCode-style problems, each of the difficulty and pattern
                   the plan gives it, so the two problems need different techniques. Do not reuse a well-known
                   problem (such as Two Sum or Valid Parentheses) and do not tell a story: state the task directly,
                   as LeetCode does. The candidate implements one public method of class Solution that takes the
                   parameters and returns the answer; the problem has no input reading or printing.
                   parameterNames are the method's parameter names in order. Every input (examples and testInputs)
                   has exactly one line per parameter, in LeetCode notation: an int as 9, a String as "abc", an int[]
                   as [2,7,11,15], a String[] as ["a","b"], an int[][] as [[1,2],[3,4]], a char[][] as
                   [["1","0"],["0","1"]]. Outputs use the same notation. Use only these parameter types and long,
                   boolean, double and List<Integer>.
                   starterCode is class Solution with the method's signature and a body with only a TODO comment and
                   a placeholder return value, so it compiles.
                   referenceSolution is the same class with the method fully and correctly implemented, efficient
                   enough for the constraints.
                   harness is public class Main: its main method reads each parameter in order with the Judge helper,
                   calls new Solution() and the method, and prints the returned value with Judge.print. Judge is
                   provided by the server and needs no import:
                   %s
                   examples are 2-3 small inputs with their outputs. constraints list the limits of every parameter,
                   one per line, such as 1 <= nums.length <= 10^4.
                   testInputs are 6-8 different small inputs (at most 10 short lines each) in the same format,
                   including edge cases such as the smallest input.
                   Inputs only: the expected outputs are computed by running referenceSolution.
                Storytelling: the story questions start with a scenario, a story addressed to the candidate as "you",
                in three paragraphs: the setting, what happened, and the details to work with. Use the setting, role
                and opening the plan gives each story, and never begin a story with "You are". Make it vivid and
                concrete: named colleagues, service names, real numbers, times and error messages. Never reuse a
                company name, a colleague's name or a sentence in another story. The story holds everything needed
                to answer but never gives the answer away. The question comes after the story and is short.

                Plan (follow it exactly; it keeps the questions varied):
                %s""".formatted(seniority.label(), seniority.description(), seniority.guidance(),
                AssessmentSchema.CODING_QUESTIONS, AssessmentSchema.STORY_QUESTIONS, AssessmentSchema.CODE_QUESTIONS,
                AssessmentSchema.CONCEPT_QUESTIONS, AssessmentSchema.CODING_QUESTIONS,
                JudgeProgram.describe().indent(3).strip(), plan.describe());
        log.debug("Question plan:\n{}", plan.describe());

        // Low temperature: factual accuracy matters more than variety here (the plan provides the variety).
        // A full assessment (10 multiple-choice and 2 coding questions) is about 3,500-4,500 tokens. The limit
        // leaves room for that but stops a model that is stuck repeating itself after a few minutes. Prompt plus
        // limit must fit the context length set in LM Studio (8192 or more).
        LlmAssessment output = llmClient.chat(
                new LlmClient.Prompt(SYSTEM_PROMPT, userPrompt, "assessment",
                        AssessmentSchema.schema(), MAX_ANSWER_TOKENS, 0.3),
                LlmAssessment.class);
        validate(output);
        List<LlmMultipleChoice> questions =
                mixQuestions(output.storyQuestions(), output.codeQuestions(), output.conceptQuestions());
        if (!questions.stream().allMatch(AssessmentGenerator::isValid)) {
            throw new AssessmentGenerationException("The model returned a malformed question. Please try again.");
        }
        List<GeneratedAssessment.CodingQuestion> coding = new ArrayList<>();
        for (int i = 0; i < AssessmentSchema.CODING_QUESTIONS; i++) {
            coding.add(toCodingQuestion(output.codingQuestions().get(i), plan.codingQuestions().get(i).difficulty()));
        }
        return new GeneratedAssessment(shuffleOptions(questions), List.copyOf(coding));
    }

    // The schema should already guarantee this; checked anyway in case the server ignores response_format.
    private static void validate(LlmAssessment output) {
        if (!hasSize(output.storyQuestions(), AssessmentSchema.STORY_QUESTIONS)
                || !hasSize(output.codeQuestions(), AssessmentSchema.CODE_QUESTIONS)
                || !hasSize(output.conceptQuestions(), AssessmentSchema.CONCEPT_QUESTIONS)
                || !hasSize(output.codingQuestions(), AssessmentSchema.CODING_QUESTIONS)
                || output.codingQuestions().stream().anyMatch(q -> q == null)) {
            throw new AssessmentGenerationException("The model returned an incomplete assessment. Please try again.");
        }
        // A "What does this code print?" question without its code cannot be answered.
        if (output.codeQuestions().stream().anyMatch(q -> cleanCode(q.code()) == null)) {
            throw new AssessmentGenerationException("The model returned a code question without its code. "
                    + "Please try again.");
        }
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
        List<LlmMultipleChoice> shortQuestions = alternate(
                code.stream().map(q -> new LlmMultipleChoice(q.topic(), null, cleanCode(q.code()), q.question(),
                        q.correctAnswer(), q.wrongAnswers(), q.explanation())).toList(),
                concept.stream().map(q -> new LlmMultipleChoice(q.topic(), null, null, q.question(),
                        q.correctAnswer(), q.wrongAnswers(), q.explanation())).toList());
        List<LlmMultipleChoice> storyQuestions = stories.stream()
                .map(q -> new LlmMultipleChoice(q.topic(), LlmStory.text(q.scenario()), cleanCode(q.code()),
                        q.question(), q.correctAnswer(), q.wrongAnswers(), q.explanation()))
                .toList();
        return alternate(shortQuestions, storyQuestions);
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

    private static boolean isValid(LlmMultipleChoice q) {
        if (q.correctAnswer() == null || q.correctAnswer().isBlank()
                || q.wrongAnswers() == null || q.wrongAnswers().size() != 3) {
            return false;
        }
        Set<String> distinct = new HashSet<>();
        distinct.add(normalize(q.correctAnswer()));
        for (String wrong : q.wrongAnswers()) {
            if (wrong == null || wrong.isBlank() || !distinct.add(normalize(wrong))) {
                return false;
            }
        }
        return true;
    }

    private static String normalize(String answer) {
        return answer.trim().toLowerCase(Locale.ROOT);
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

    /** Shuffles each question's answers, so the correct position is random and always matches the answer text. */
    private static List<GeneratedAssessment.MultipleChoiceQuestion> shuffleOptions(List<LlmMultipleChoice> questions) {
        return questions.stream()
                .map(q -> {
                    List<String> options = new ArrayList<>(q.wrongAnswers());
                    options.add(q.correctAnswer());
                    Collections.shuffle(options);
                    return new GeneratedAssessment.MultipleChoiceQuestion(q.topic(), q.scenario(), q.code(),
                            q.question(), options, options.indexOf(q.correctAnswer()), q.explanation());
                })
                .toList();
    }

    /** The JSON shape the LLM must return; must stay in sync with {@link AssessmentSchema}. */
    record LlmAssessment(
            List<LlmStoryQuestion> storyQuestions,
            List<LlmCodeQuestion> codeQuestions,
            List<LlmConceptQuestion> conceptQuestions,
            List<LlmCodingQuestion> codingQuestions
    ) {
    }

    /** {@code code} is empty when the story has no code. */
    record LlmStoryQuestion(
            String topic,
            LlmStory scenario,
            String code,
            String question,
            String correctAnswer,
            List<String> wrongAnswers,
            String explanation
    ) {
    }

    /** {@code kind} only steers the model (see {@link QuestionPlan}); it is not stored. */
    record LlmCodeQuestion(
            String topic,
            String kind,
            String code,
            String question,
            String correctAnswer,
            List<String> wrongAnswers,
            String explanation
    ) {
    }

    /** {@code kind} only steers the model (see {@link QuestionPlan}); it is not stored. */
    record LlmConceptQuestion(
            String topic,
            String kind,
            String question,
            String correctAnswer,
            List<String> wrongAnswers,
            String explanation
    ) {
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
            List<String> wrongAnswers,
            String explanation
    ) {
    }
}
