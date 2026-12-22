package interviewer.inw.assessment;

import java.util.List;
import java.util.Map;

import static interviewer.inw.llm.JsonSchemas.array;
import static interviewer.inw.llm.JsonSchemas.bool;
import static interviewer.inw.llm.JsonSchemas.integerBetween;
import static interviewer.inw.llm.JsonSchemas.object;
import static interviewer.inw.llm.JsonSchemas.oneOf;
import static interviewer.inw.llm.JsonSchemas.props;
import static interviewer.inw.llm.JsonSchemas.string;

/**
 * JSON schemas for generating an assessment: one for the multiple-choice questions, one for the code review question,
 * one for the design question and one for reviewing the multiple-choice questions. The schema makes the model answer
 * with JSON of that shape (including the number of questions). The API does not enforce length limits, so the MAX_*
 * values below are only told to the model; the Java checks on the answer enforce them
 * ({@link MultipleChoiceChecks#lengthProblems}, {@code AssessmentGenerator.toCodeReview} and {@code toDesign}, with a 1.5x
 * tolerance). Property order matters: the model writes the fields in order, so it reasons before it answers.
 */
public final class AssessmentSchema {

    /**
     * Fixed topic names, so results can be grouped by topic on the "Learn from Mistakes" page
     * (free text gives "Concurrency", "Java Concurrency", "Multithreading", ...).
     * Declared before the schemas, which use it.
     */
    public static final List<String> TOPICS = List.of(
            "Java Language", "Collections", "Data Structures & Algorithms", "Web & REST APIs", "Exceptions",
            "Concurrency", "JVM & Performance", "Testing", "Databases & SQL", "Spring & Hibernate", "System Design",
            "Security", "Messaging & Distributed Systems", "Build & DevOps",
            "AI-Assisted Development");

    /**
     * The 10 multiple-choice questions: story questions, code questions (about a code snippet) and concept
     * questions (short and direct). {@link AssessmentGenerator#mixQuestions} interleaves them.
     */
    // 30% narrative (story) questions, 70% direct ones (code snippets and concept questions).
    static final int STORY_QUESTIONS = 3;
    static final int CODE_QUESTIONS = 3;
    static final int CONCEPT_QUESTIONS = 4;

    /** {@link QuestionPlan} gives every question of a group a different kind (see {@link QuestionKinds}). */
    static final List<String> STORY_KINDS = QuestionKinds.names(QuestionKinds.STORY);
    static final List<String> CODE_KINDS = QuestionKinds.names(QuestionKinds.CODE);
    static final List<String> CONCEPT_KINDS = QuestionKinds.names(QuestionKinds.CONCEPT);

    /** Code questions must have a snippet; the schema cannot enforce a length, so Java rejects shorter snippets. */
    static final int MIN_CODE_LENGTH = 40;

    /*
     * Upper bounds in characters for every free-text field, well above what a normal answer needs. A model
     * can get stuck repeating itself (once it wrote "12345\n67890\n..." into a test input until the output limit
     * was hit and the whole assessment was lost); the Java checks reject such an answer.
     */
    /** Answer options, title, example input/output, a test input. */
    static final int MAX_SHORT = 400;
    /** Story paragraphs, questions, explanations, the problem description and constraints. */
    static final int MAX_TEXT = 1200;
    /** Code snippets, starter code and the reference solution. */
    static final int MAX_CODE = 4000;

    private static final String SETTING = "Paragraph 1 of the story: the company, its product or system, "
            + "and your role in the team";

    /** The mistake behind a wrong answer; it only steers the model. */
    static final int MAX_MISTAKE = 200;
    /** What kind of answer all four options are; it only steers the model. */
    static final int MAX_ANSWER_FORMAT = 120;
    /** The reviewer's reasoning about one question. */
    static final int MAX_REVIEW_REASONING = 300;

    /** The letters the reviewer sees the options under (see {@code QuestionReviewer}). */
    static final List<String> OPTION_LETTERS = List.of("A", "B", "C", "D");

    // Written before the answers, so all four options answer the question in the same form.
    private static final Map<String, Object> ANSWER_FORMAT = string("What every one of the four answers is, so they "
            + "all answer this question in the same form: for example \"the printed output\", \"the line with the "
            + "bug\", \"an HTTP status code\" or \"a statement about HashMap iteration order\"", 0, MAX_ANSWER_FORMAT);
    // Written before the answers: the model works the answer out first instead of justifying a guess afterwards.
    private static final Map<String, Object> EXPLANATION = text("Work out the correct answer step by step (trace the "
            + "code when there is code) and say why it is right; never mention letters or positions");
    // The server shuffles correctAnswer and wrongAnswers into 4 options, so the model never has to pick an index.
    private static final Map<String, Object> CORRECT_ANSWER =
            shortText("The single correct answer, in the answerFormat, without a letter prefix");
    // Each wrong answer starts from a concrete misconception, so it is about this question and plausible.
    private static final Map<String, Object> WRONG_ANSWERS = array(object(props(
            "mistake", string("A specific, common misconception about this exact question, such as \"thinks == "
                    + "compares the contents of two Strings\"", 0, MAX_MISTAKE),
            "answer", shortText("A near miss: the same kind of thing as correctAnswer, about the same subject and "
                    + "using the same names, that a candidate with that misconception would choose; in the "
                    + "answerFormat, about as long as correctAnswer, without a letter prefix")
    )), 3);

    private static final Map<String, Object> STORY_QUESTION = object(props(
        "topic", oneOf(TOPICS, "The topic this question tests"),
        // Chosen before the story is written, so the model commits to the planned kind of question.
        "kind", oneOf(STORY_KINDS, "The kind of question"),
        // Three required paragraphs, so the grammar forces a full story before every question.
        "scenario", story(SETTING,
                "Paragraph 2: what happened or what is planned, in order, with concrete details such as "
                        + "colleagues' names, numbers and times",
                "Paragraph 3: the details the question needs: numbers, requirements, constraints, logs or "
                        + "messages (code goes in the code field, not here)"),
        "code", code("The Java code the story is about, with real line breaks and no markdown "
                + "fences, or an empty string when the story has no code", 0),
        "question", text("The question about the story, asked after it"),
        "answerFormat", ANSWER_FORMAT,
        "explanation", EXPLANATION,
        "correctAnswer", CORRECT_ANSWER,
        "wrongAnswers", WRONG_ANSWERS
    ));

    private static final Map<String, Object> CODE_QUESTION = object(props(
        "topic", oneOf(TOPICS, "The topic this question tests"),
        // Chosen before the question is written, so the model commits to the planned kind.
        "kind", oneOf(CODE_KINDS, "The kind of question"),
        "code", code("The complete code snippet (Java, or SQL for a database theme), with real line "
                + "breaks and no markdown fences", MIN_CODE_LENGTH),
        "question", text("A short question about the code above, without repeating the code"),
        "answerFormat", ANSWER_FORMAT,
        "explanation", EXPLANATION,
        "correctAnswer", CORRECT_ANSWER,
        "wrongAnswers", WRONG_ANSWERS
    ));

    private static final Map<String, Object> CONCEPT_QUESTION = object(props(
        "topic", oneOf(TOPICS, "The topic this question tests"),
        "kind", oneOf(CONCEPT_KINDS, "The kind of question"),
        "question", text("A short, direct question without a story or code"),
        "answerFormat", ANSWER_FORMAT,
        "explanation", EXPLANATION,
        "correctAnswer", CORRECT_ANSWER,
        "wrongAnswers", WRONG_ANSWERS
    ));


    /** The code of a code review question: longer than a snippet, a whole small service. */
    static final int MAX_REVIEW_CODE = 7000;

    /** What the planted issues of a code review question can be about. */
    static final List<String> ISSUE_CATEGORIES = List.of("BUG", "SECURITY", "PERFORMANCE", "CONCURRENCY",
            "PERSISTENCE", "DESIGN", "API_MISUSE", "EDGE_CASE");

    /** The limits of the two soft fields of the AI-code review question; Java checks them, not the model. */
    static final int MAX_AI_PROMPT = 400;
    static final int MAX_PROMPT_GAP = 200;

    /** The requirements of a design question and the points of its rubric. */
    static final int MIN_REQUIREMENTS = 3;
    static final int MAX_REQUIREMENTS = 6;
    static final int MIN_RUBRIC_ITEMS = 5;
    static final int MAX_RUBRIC_ITEMS = 8;
    static final int MAX_RUBRIC_WEIGHT = 3;

    private AssessmentSchema() {
    }

    /**
     * The schema for the code review question with exactly {@code issues} planted issues. The issues come before the
     * code, so the model decides what to plant first and then writes code that contains it.
     */
    static Map<String, Object> codeReview(int issues) {
        return object(props(
                "topic", oneOf(TOPICS, "The topic the code is mainly about"),
                "title", shortText("A short title for the code, such as \"Refund service\""),
                "context", text("Two or three sentences addressed to the candidate: what the code does in its "
                        + "application and that a colleague asks for a review before it is merged. Never hint at an "
                        + "issue."),
                "aiPrompt", text("The short, realistic and slightly under-specified request (one to three "
                        + "sentences, at most 400 characters) that a developer gave an AI coding assistant, which "
                        + "produced the code below. Name the stack. Never hint at an issue."),
                "issues", array(object(props(
                        "category", oneOf(ISSUE_CATEGORIES, "What kind of issue this is"),
                        "location", shortText("The exact name of the method or field where the issue is, spelled "
                                + "exactly as in the code, such as refund or retryCount"),
                        "description", text("What is wrong and what goes wrong because of it, in one or two "
                                + "sentences"),
                        "fix", text("How to fix it, in one or two sentences"),
                        "promptGap", shortText("One sentence (at most 200 characters): what the developer's request "
                                + "should have said to prevent this issue")
                )), issues),
                "code", string("The complete Java code with every issue above in it, with real line breaks and no "
                        + "markdown fences. No comment may point at an issue.", MIN_CODE_LENGTH, MAX_REVIEW_CODE)));
    }

    /** The schema for the architecture design question; the rubric is only used for grading, never shown. */
    static Map<String, Object> design() {
        return object(props(
                "topic", oneOf(TOPICS, "The topic the design is mainly about"),
                "title", shortText("A short title, such as \"Order service for a food delivery app\""),
                "scenario", text("The situation addressed to the candidate as \"you\": the product, its users and "
                        + "the numbers that matter (users, requests per second, data size). Invent a company name."),
                "requirements", array(shortText("One requirement or constraint the design must meet"),
                        MIN_REQUIREMENTS, MAX_REQUIREMENTS),
                "rubric", array(object(props(
                        "point", shortText("One thing a good answer covers or decides, such as \"Makes the payment "
                                + "call idempotent with a key, so a retry cannot charge twice\""),
                        "weight", integerBetween(1, MAX_RUBRIC_WEIGHT, "How important it is: 1 nice to have, "
                                + "2 expected, 3 essential")
                )), MIN_RUBRIC_ITEMS, MAX_RUBRIC_ITEMS)));
    }

    /** The listed topic spelled like the model wrote it in any letter case; other text is returned as it is. */
    static String canonicalTopic(String topic) {
        if (topic == null) {
            return null;
        }
        return TOPICS.stream().filter(t -> t.equalsIgnoreCase(topic.strip())).findFirst().orElse(topic);
    }

    /** The schema for the multiple-choice questions; a group with no questions is left out. */
    static Map<String, Object> multipleChoice(int storyQuestions, int codeQuestions, int conceptQuestions) {
        Map<String, Object> groups = props();
        if (storyQuestions > 0) {
            groups.put("storyQuestions", array(STORY_QUESTION, storyQuestions));
        }
        if (codeQuestions > 0) {
            groups.put("codeQuestions", array(CODE_QUESTION, codeQuestions));
        }
        if (conceptQuestions > 0) {
            groups.put("conceptQuestions", array(CONCEPT_QUESTION, conceptQuestions));
        }
        return object(groups);
    }

    /** The schema for a blind review of {@code questions} multiple-choice questions (see {@code QuestionReviewer}). */
    static Map<String, Object> review(int questions) {
        return object(props("reviews", array(object(props(
                "reasoning", string("Solve the question yourself in at most two sentences", 0, MAX_REVIEW_REASONING),
                "answer", oneOf(OPTION_LETTERS, "The letter of the option you think is correct"),
                "unrelatedOptions", array(oneOf(OPTION_LETTERS, "An option that does not answer this question"), 0, 3),
                "giveaway", bool("True if someone who does not know the subject could still pick the right option, "
                        + "because it is the only one that fits the question"),
                "ambiguous", bool("True if an expert could defend more than one option as correct")
        )), questions)));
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
