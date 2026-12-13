package interviewer.inw.assessment;

import interviewer.inw.assessment.AssessmentGenerator.LlmMultipleChoice;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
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

    // "All of the above", "None of these", "Both A and B": the options are shuffled, so these make no sense.
    private static final Pattern CATCH_ALL = Pattern.compile(
            "(?i)\\b(all|none|both|neither) of (the )?(above|these|them|options|answers|previous)\\b"
                    + "|^\\s*(both|neither)\\s+\\(?[A-D]\\)?\\s+(and|nor)\\s+\\(?[A-D]\\)?\\W*$");
    // "option B", "answer (C)", "the first answer": the options are shuffled, so letters and positions are wrong.
    private static final Pattern LETTER_OR_POSITION = Pattern.compile(
            "\\b(?i:option|answer|choice)\\s+\\(?[A-D]\\)?(?![\\w(])"
                    + "|(?i)\\b(first|second|third|fourth|last) (option|answer|choice)\\b");

    private MultipleChoiceChecks() {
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
