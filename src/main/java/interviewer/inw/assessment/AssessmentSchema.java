package interviewer.inw.assessment;

import java.util.List;
import java.util.Map;

import static interviewer.inw.llm.JsonSchemas.array;
import static interviewer.inw.llm.JsonSchemas.object;
import static interviewer.inw.llm.JsonSchemas.oneOf;
import static interviewer.inw.llm.JsonSchemas.props;
import static interviewer.inw.llm.JsonSchemas.string;

/**
 * JSON schema for a generated assessment. LM Studio turns it into a grammar, so the model can only
 * produce JSON of this exact shape (including exactly 10 questions). Property order matters.
 */
final class AssessmentSchema {

    /**
     * Fixed topic names, so results can be grouped by topic on the "Learn from Mistakes" page
     * (free text gives "Concurrency", "Java Concurrency", "Multithreading", ...).
     * Declared before the schemas, which use it.
     */
    static final List<String> TOPICS = List.of(
            "Java Language", "Collections", "Data Structures & Algorithms", "Web & REST APIs", "Exceptions",
            "Concurrency", "JVM & Performance", "Testing", "Databases & SQL", "Spring & Hibernate", "System Design");

    /**
     * The 10 multiple-choice questions: story questions, code questions (about a code snippet) and concept
     * questions (short and direct). {@link AssessmentGenerator#mixQuestions} interleaves them.
     */
    static final int STORY_QUESTIONS = 5;
    static final int CODE_QUESTIONS = 3;
    static final int CONCEPT_QUESTIONS = 2;

    /** {@link QuestionPlan} gives each code question and each concept question a different kind. */
    static final List<String> CODE_KINDS = List.of("predict the output", "find the bug", "choose the fix");
    static final List<String> CONCEPT_KINDS = List.of("concept check", "best practice", "compare options");

    /** Code questions must have a snippet; the grammar won't let the model close the string before this length. */
    static final int MIN_CODE_LENGTH = 40;

    /*
     * Upper bounds in characters for every free-text field, well above what a normal answer needs. A small model
     * can get stuck repeating itself (once it wrote "12345\n67890\n..." into a test input until the context was
     * full and the whole assessment was lost); the grammar then makes it close the string and carry on.
     */
    /** Answer options, title, example input/output, a test input, an expected point. */
    static final int MAX_SHORT = 400;
    /** Story paragraphs, questions, explanations, the problem description and constraints. */
    static final int MAX_TEXT = 1200;
    /** Code snippets, starter code and the reference solution. */
    static final int MAX_CODE = 4000;

    private static final String SETTING = "Paragraph 1 of the story: the company, its product or system, "
            + "and your role in the team";

    // The server shuffles correctAnswer and wrongAnswers into 4 options, so the model never has to pick an index.
    private static final Map<String, Object> CORRECT_ANSWER =
            shortText("The single correct answer, without a letter prefix");
    private static final Map<String, Object> WRONG_ANSWERS =
            array(shortText("A plausible but definitely incorrect answer, without a letter prefix"), 3);
    private static final Map<String, Object> EXPLANATION =
            text("Why correctAnswer is right for this question; never mention letters or positions");

    /** The number of LeetCode-style coding questions; each has its own timed section. */
    static final int CODING_QUESTIONS = 2;

    private static final Map<String, Object> SCHEMA = build();

    private AssessmentSchema() {
    }

    static Map<String, Object> schema() {
        return SCHEMA;
    }

    private static Map<String, Object> build() {
        return object(props(
            "storyQuestions", array(object(props(
                    "topic", oneOf(TOPICS, "The topic this question tests"),
                    // Three required paragraphs, so the grammar forces a full story before every question.
                    "scenario", story(SETTING,
                            "Paragraph 2: what happened, in order, with concrete details such as colleagues' names, "
                                    + "numbers and times",
                            "Paragraph 3: what you observed: logs, metrics or error messages (code goes in the "
                                    + "code field, not here)"),
                    "code", code("The Java code the story is about, with real line breaks and no markdown "
                            + "fences, or an empty string when the story has no code", 0),
                    "question", text("The question about the story, asked after it"),
                    "correctAnswer", CORRECT_ANSWER,
                    "wrongAnswers", WRONG_ANSWERS,
                    "explanation", EXPLANATION
            )), STORY_QUESTIONS),
            "codeQuestions", array(object(props(
                    "topic", oneOf(TOPICS, "The topic this question tests"),
                    // Chosen before the question is written, so the model commits to the planned kind.
                    "kind", oneOf(CODE_KINDS, "The kind of question"),
                    "code", code("The complete code snippet (Java, or SQL for a database theme), with real line "
                            + "breaks and no markdown fences", MIN_CODE_LENGTH),
                    "question", text("A short question about the code above, without repeating the code"),
                    "correctAnswer", CORRECT_ANSWER,
                    "wrongAnswers", WRONG_ANSWERS,
                    "explanation", EXPLANATION
            )), CODE_QUESTIONS),
            "conceptQuestions", array(object(props(
                    "topic", oneOf(TOPICS, "The topic this question tests"),
                    "kind", oneOf(CONCEPT_KINDS, "The kind of question"),
                    "question", text("A short, direct question without a story or code"),
                    "correctAnswer", CORRECT_ANSWER,
                    "wrongAnswers", WRONG_ANSWERS,
                    "explanation", EXPLANATION
            )), CONCEPT_QUESTIONS),
            "codingQuestions", array(object(props(
                    "title", shortText("Problem title"),
                    "description", text("The LeetCode-style problem statement: what the method receives and what it "
                            + "returns, without a story and without any input or output format"),
                    "parameterNames", array(shortText("A parameter name of the method, in order"), 1, 4),
                    "examples", array(object(props(
                            "input", shortText("One parameter per line, in LeetCode notation such as [2,7,11,15] "
                                    + "or \"abc\""),
                            "output", shortText("The returned value in LeetCode notation")
                    )), 2, 3),
                    "constraints", text("LeetCode-style constraints, one per line, such as 1 <= nums.length <= 10^4"),
                    "starterCode", code("class Solution with the one public method, whose body is only a TODO "
                            + "comment and a placeholder return value", 0),
                    // Written after the starter code, so the model only has to fill in the method. Never shown.
                    "referenceSolution", code("The same class Solution with the method correctly implemented", 0),
                    "harness", code("public class Main whose main method reads every parameter with Judge, calls "
                            + "new Solution() and prints the result with Judge.print", 0),
                    "testInputs", array(shortText("A small test input in the same format as the example inputs: "
                            + "one parameter per line"), 6, 8)
            )), CODING_QUESTIONS)
        ));
    }

    /** A story told in three paragraphs; the server joins them (see {@code AssessmentGenerator.LlmStory}). */
    private static Map<String, Object> story(String setting, String situation, String details) {
        return object(props(
                "setting", text(setting),
                "situation", text(situation),
                "details", text(details)));
    }

    private static Map<String, Object> shortText(String description) {
        return string(description, 0, MAX_SHORT);
    }

    private static Map<String, Object> text(String description) {
        return string(description, 0, MAX_TEXT);
    }

    private static Map<String, Object> code(String description, int minLength) {
        return string(description, minLength, MAX_CODE);
    }
}
