package interviewer.inw.assessment;

import interviewer.inw.assessment.AssessmentGenerator.LlmMultipleChoice;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Rule checks for a generated multiple-choice question, run on the server before the question is used. A question
 * that fails one is rewritten by the model (see {@link AssessmentGenerator}); the problems are written so they can
 * be quoted in that prompt.
 */
final class MultipleChoiceChecks {

    /** The correct answer gives itself away when it is this many times as long as every wrong answer... */
    static final double GIVEAWAY_RATIO = 2.5;
    /** ...and at least this long (short answers such as "3" and "10" may differ a lot). */
    static final int GIVEAWAY_MIN_LENGTH = 40;

    /** The model may overshoot the limits it is told about a little; only fields this many times longer fail. */
    static final double LENGTH_TOLERANCE = 1.5;

    // "All of the above", "None of these", "Both A and B": the options are shuffled, so these make no sense.
    private static final Pattern CATCH_ALL = Pattern.compile(
            "(?i)\\b(all|none|both|neither) of (the )?(above|these|them|options|answers|previous)\\b"
                    + "|^\\s*(both|neither)\\s+\\(?[A-D]\\)?\\s+(and|nor)\\s+\\(?[A-D]\\)?\\W*$");
    // "option B", "answer (C)", "the first answer": the options are shuffled, so letters and positions are wrong.
    private static final Pattern LETTER_OR_POSITION = Pattern.compile(
            "\\b(?i:option|answer|choice)\\s+\\(?[A-D]\\)?(?![\\w(])"
                    + "|(?i)\\b(first|second|third|fourth|last) (option|answer|choice)\\b");

    // "What is wrong", "which bug", "the most likely cause", "how to fix": only some kinds may ask this.
    private static final Pattern ASKS_WHAT_IS_WRONG = Pattern.compile(String.join("|",
            "(?i)\\bwhat('s|\\s+is|\\s+went)\\s+wrong\\b",
            "(?i)\\b(which|what)\\s+(bug|problem|issue|mistake|defect)\\b",
            "(?i)\\bwhat\\s+(is|was)\\s+the\\s+(most\\s+likely\\s+|root\\s+)?cause\\b",
            "(?i)\\b(most\\s+likely|root)\\s+cause\\b|\\bwhat\\s+caused\\b",
            "(?i)\\b(how|best\\s+way)\\s+(to|do\\s+you|would\\s+you|should\\s+you|can\\s+you)\\s+fix\\b",
            "(?i)\\bwhich\\s+(change|fix)\\b.*\\b(fix|correct|work)"));

    // Words and identifiers, split at camel case ("HashMap" gives hashmap, hash and map).
    private static final Pattern WORD = Pattern.compile("[A-Za-z][A-Za-z0-9_]*");
    private static final Pattern CAMEL_PART = Pattern.compile("[A-Z]?[a-z0-9]+|[A-Z]+(?![a-z])");
    private static final Set<String> STOP_WORDS = Set.of("the", "and", "for", "with", "that", "this", "these",
            "those", "from", "into", "onto", "are", "was", "were", "been", "being", "has", "have", "had", "not", "but",
            "you", "your", "its", "can", "cannot", "will", "would", "should", "could", "may", "might", "must", "use",
            "used", "using", "uses", "when", "which", "what", "how", "why", "who", "all", "any", "each", "one", "two",
            "three", "only", "more", "most", "less", "than", "then", "there", "their", "they", "them", "does", "did",
            "done", "also", "because", "after", "before", "out", "same", "other", "new", "make", "makes", "get",
            "gets", "set", "sets", "just", "very", "such", "some", "every", "both", "never", "always", "here", "about",
            "over", "under", "between", "while", "where", "it's", "true", "false", "following", "statement",
            "correct", "way", "happen", "happens", "first");

    private MultipleChoiceChecks() {
    }

    /** Problems that only cost a rewrite and never fail the assessment. */
    static List<String> softProblems(LlmMultipleChoice q) {
        List<String> problems = new ArrayList<>(kindProblems(q));
        problems.addAll(unrelatedAnswerProblems(q));
        return problems;
    }

    /**
     * Flags a question whose correct answer uses the question's words while at least two wrong answers share no word
     * with the question or the correct answer: they are about something else, so the correct answer is the only one
     * that fits. Code questions are skipped: their answers are often outputs and values without such words.
     */
    static List<String> unrelatedAnswerProblems(LlmMultipleChoice q) {
        if (isBlank(q.correctAnswer()) || q.wrongAnswers() == null
                || QuestionKinds.CODE.contains(QuestionKinds.byName(q.kind()))) {
            return List.of();
        }
        Set<String> context = contentWords(String.join(" ", nullToEmpty(q.question()), nullToEmpty(q.scenario()),
                nullToEmpty(q.code())));
        Set<String> correct = contentWords(q.correctAnswer());
        if (Collections.disjoint(correct, context)) {
            return List.of();
        }
        context.addAll(correct);
        List<String> unrelated = new ArrayList<>();
        for (String answer : wrongAnswers(q)) {
            Set<String> words = contentWords(answer);
            if (words.size() >= 2 && Collections.disjoint(words, context)) {
                unrelated.add("\"" + answer.strip() + "\"");
            }
        }
        if (unrelated.size() < 2) {
            return List.of();
        }
        return List.of("these wrong answers are about something other than the question, so the correct answer is "
                + "the only one that fits and is easy to guess: " + String.join(", ", unrelated) + ". Every wrong "
                + "answer must be a near miss about the same subject as the correct answer");
    }

    /** The lower-case words of a text without stop words, with camel-case parts and plurals reduced. */
    static Set<String> contentWords(String text) {
        Set<String> words = new HashSet<>();
        if (text == null) {
            return words;
        }
        Matcher word = WORD.matcher(text);
        while (word.find()) {
            addWord(words, word.group());
            Matcher part = CAMEL_PART.matcher(word.group());
            while (part.find()) {
                addWord(words, part.group());
            }
        }
        return words;
    }

    private static void addWord(Set<String> words, String word) {
        String lower = word.toLowerCase(Locale.ROOT);
        if (lower.length() >= 3 && !STOP_WORDS.contains(lower)) {
            words.add(singular(lower));
        }
    }

    private static String singular(String word) {
        if (word.length() > 4 && word.endsWith("ies")) {
            return word.substring(0, word.length() - 3) + "y";
        }
        if (word.length() > 3 && word.endsWith("s") && !word.endsWith("ss")) {
            return word.substring(0, word.length() - 1);
        }
        return word;
    }

    private static String nullToEmpty(String text) {
        return text == null ? "" : text;
    }

    /**
     * Problems that only cost a rewrite: the question asks what is wrong (a bug, a cause or a fix) although its kind
     * asks something else. Empty for an unknown kind.
     */
    static List<String> kindProblems(LlmMultipleChoice q) {
        QuestionKinds.Kind kind = q.kind() == null ? null : QuestionKinds.byName(q.kind());
        if (kind == null || kind.asksWhatIsWrong() || isBlank(q.question())
                || !ASKS_WHAT_IS_WRONG.matcher(q.question()).find()) {
            return List.of();
        }
        return List.of("it asks what is wrong, but it is a \"" + kind.name() + "\" question, which must "
                + kind.instruction());
    }

    /**
     * What is wrong with the question; empty when it passes.
     *
     * @param requiresCode a code question: it cannot be answered without its snippet
     */
    static List<String> problems(LlmMultipleChoice q, boolean requiresCode) {
        List<String> problems = new ArrayList<>();
        if (requiresCode && (q.code() == null || q.code().isBlank())) {
            problems.add("the code snippet is missing");
        }
        if (isBlank(q.question())) {
            problems.add("the question is empty");
        }
        problems.addAll(lengthProblems(q));
        if (isBlank(q.correctAnswer())) {
            problems.add("the correct answer is empty");
            return problems;
        }
        List<String> wrong = wrongAnswers(q);
        if (wrong.size() != 3 || wrong.stream().anyMatch(MultipleChoiceChecks::isBlank)) {
            problems.add("it needs exactly 3 non-empty wrong answers");
            return problems;
        }
        Set<String> distinct = new HashSet<>();
        distinct.add(normalize(q.correctAnswer()));
        if (!wrong.stream().allMatch(answer -> distinct.add(normalize(answer)))) {
            problems.add("two of its answers are the same");
        }
        List<String> options = new ArrayList<>(wrong);
        options.add(q.correctAnswer());
        if (options.stream().anyMatch(option -> CATCH_ALL.matcher(option).find())) {
            problems.add("an answer is a catch-all such as \"all of the above\", which makes no sense once the "
                    + "answers are shuffled");
        }
        if (options.stream().anyMatch(option -> LETTER_OR_POSITION.matcher(option).find())
                || (q.explanation() != null && LETTER_OR_POSITION.matcher(q.explanation()).find())) {
            problems.add("an answer or the explanation refers to an option by letter or position, but the answers "
                    + "are shuffled");
        }
        int longestWrong = wrong.stream().mapToInt(answer -> answer.strip().length()).max().orElse(0);
        int correct = q.correctAnswer().strip().length();
        if (correct >= GIVEAWAY_MIN_LENGTH && correct > GIVEAWAY_RATIO * longestWrong) {
            problems.add("the correct answer is much longer and more detailed than the wrong answers, which gives "
                    + "it away");
        }
        return problems;
    }

    /**
     * Fields longer than {@link AssessmentSchema} allows, with {@link #LENGTH_TOLERANCE}. The API does not enforce the
     * limits, so a model stuck repeating itself is caught here.
     */
    static List<String> lengthProblems(LlmMultipleChoice q) {
        List<String> problems = new ArrayList<>();
        // The scenario is three paragraphs joined together.
        checkLength(problems, "the story", q.scenario(), 3 * AssessmentSchema.MAX_TEXT);
        checkLength(problems, "the code", q.code(), AssessmentSchema.MAX_CODE);
        checkLength(problems, "the question", q.question(), AssessmentSchema.MAX_TEXT);
        checkLength(problems, "the explanation", q.explanation(), AssessmentSchema.MAX_TEXT);
        checkLength(problems, "the correct answer", q.correctAnswer(), AssessmentSchema.MAX_SHORT);
        if (q.wrongAnswers() != null) {
            for (AssessmentGenerator.LlmWrongAnswer w : q.wrongAnswers()) {
                if (w != null) {
                    checkLength(problems, "a wrong answer", w.answer(), AssessmentSchema.MAX_SHORT);
                    checkLength(problems, "a mistake", w.mistake(), AssessmentSchema.MAX_MISTAKE);
                }
            }
        }
        return problems;
    }

    /** Adds a problem when {@code text} is more than {@link #LENGTH_TOLERANCE} times the limit. */
    static void checkLength(List<String> problems, String field, String text, int max) {
        if (text != null && text.length() > max * LENGTH_TOLERANCE) {
            problems.add(field + " is far too long (" + text.length() + " characters, at most " + max + ")");
        }
    }

    private static List<String> wrongAnswers(LlmMultipleChoice q) {
        if (q.wrongAnswers() == null) {
            return List.of();
        }
        return q.wrongAnswers().stream().map(w -> w == null ? null : w.answer()).toList();
    }

    private static boolean isBlank(String text) {
        return text == null || text.isBlank();
    }

    private static String normalize(String answer) {
        return answer.strip().toLowerCase(Locale.ROOT);
    }
}
