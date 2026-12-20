package interviewer.inw.assessment;

import interviewer.inw.assessment.AssessmentGenerator.LlmMultipleChoice;
import interviewer.inw.llm.LlmClient;
import interviewer.inw.llm.LlmUsageLimitException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Random;
import java.util.Set;

/**
 * Lets the model check the generated multiple-choice questions in a separate call: it solves each one blind (the
 * correct answer is not marked), names options that do not answer the question and says whether more than one
 * option can be defended, and whether the right option is easy to guess because the others do not fit. A fresh context catches mistakes the writing call talked itself into. Best effort: when
 * the review fails, nothing is flagged.
 */
final class QuestionReviewer {

    /** Reasoning of at most 300 characters plus the verdict, for every question. */
    static final int MAX_REVIEW_TOKENS = 4000;

    private static final String SYSTEM_PROMPT = """
            You are a strict senior Java interviewer checking an assessment before candidates see it.
            Solve every question yourself, independently, and report problems honestly.
            Respond only with JSON matching the required schema.
            """;

    private static final List<String> LETTERS = AssessmentSchema.OPTION_LETTERS;

    private static final Logger log = LoggerFactory.getLogger(QuestionReviewer.class);

    private final LlmClient llmClient;

    QuestionReviewer(LlmClient llmClient) {
        this.llmClient = llmClient;
    }

    /**
     * @return for every question, in order, why it should be rewritten (an empty list when it looks fine); empty
     * when the review failed or was incomplete, so a caller that needs checked questions can tell that from
     * "reviewed, no flags" ({@code .orElseGet(() -> noFlags(n))} for one that does not)
     */
    Optional<List<List<String>>> review(Seniority level, List<LlmMultipleChoice> questions, Random random) {
        List<List<String>> options = questions.stream().map(q -> shuffledOptions(q, random)).toList();
        LlmReviews result;
        try {
            result = llmClient.chatRetryingCutOff(new LlmClient.Prompt(SYSTEM_PROMPT, prompt(level, questions, options), "review",
                    AssessmentSchema.review(questions.size()), MAX_REVIEW_TOKENS), LlmReviews.class);
        } catch (GenerationCancelledException e) {
            throw e;
        } catch (LlmUsageLimitException e) {
            throw e; // not a flaky review: callers that stop at the limit (the bank job) must see it
        } catch (RuntimeException e) {
            // A cancel interrupts the model call, which then fails like any other call: that must stop the job.
            GenerationCancelledException.throwIfInterrupted();
            log.warn("Reviewing the questions failed; they are used unreviewed", e);
            return Optional.empty();
        }
        if (result == null || result.reviews() == null || result.reviews().size() != questions.size()) {
            log.warn("The question review was incomplete; the questions are used unreviewed");
            return Optional.empty();
        }
        List<List<String>> flags = new ArrayList<>();
        for (int i = 0; i < questions.size(); i++) {
            LlmReview review = result.reviews().get(i);
            if (review == null) {
                flags.add(List.of());
                continue;
            }
            List<String> reasons = flags(review, options.get(i), questions.get(i).correctAnswer());
            if (!reasons.isEmpty()) {
                log.debug("Reviewer on question {}: {}", i + 1, review.reasoning());
            }
            flags.add(reasons);
        }
        return Optional.of(flags);
    }

    /** Why the review flags a question whose options were shown in this order; empty when it does not. */
    static List<String> flags(LlmReview review, List<String> options, String correctAnswer) {
        List<String> reasons = new ArrayList<>();
        String correctLetter = LETTERS.get(options.indexOf(correctAnswer));
        int chosen = review.answer() == null ? -1 : LETTERS.indexOf(review.answer().strip().toUpperCase(Locale.ROOT));
        if (chosen >= 0 && chosen < options.size() && !LETTERS.get(chosen).equals(correctLetter)) {
            reasons.add("a reviewer who solved it chose \"" + options.get(chosen) + "\" instead of the intended "
                    + "answer, so the intended answer may be wrong or the question unclear");
        }
        Set<String> unrelated = new LinkedHashSet<>();
        if (review.unrelatedOptions() != null) {
            for (String letter : review.unrelatedOptions()) {
                int index = letter == null ? -1 : LETTERS.indexOf(letter.strip().toUpperCase(Locale.ROOT));
                if (index >= 0 && index < options.size()) {
                    unrelated.add("\"" + options.get(index) + "\"");
                }
            }
        }
        if (!unrelated.isEmpty()) {
            reasons.add("these answers do not answer the question: " + String.join(", ", unrelated));
        }
        if (Boolean.TRUE.equals(review.giveaway()) || unrelated.size() >= 2) {
            reasons.add("the right answer is easy to guess, because it is the only one that fits the question; every "
                    + "wrong answer must be a plausible answer to this same question, about the same subject");
        }
        if (Boolean.TRUE.equals(review.ambiguous())) {
            reasons.add("more than one answer can be defended as correct");
        }
        return reasons;
    }

    private static List<String> shuffledOptions(LlmMultipleChoice q, Random random) {
        List<String> options = new ArrayList<>();
        options.add(q.correctAnswer());
        if (q.wrongAnswers() != null) {
            q.wrongAnswers().stream().map(w -> w == null ? null : w.answer()).forEach(options::add);
        }
        Collections.shuffle(options, random);
        return options;
    }

    private static String prompt(Seniority level, List<LlmMultipleChoice> questions, List<List<String>> options) {
        StringBuilder text = new StringBuilder("""
                Check these %d multiple-choice questions from an assessment for a %s Java developer.
                For every question, in order:
                - reasoning: solve it yourself in at most two sentences, tracing the code when there is code;
                - answer: the letter of the option you think is correct;
                - unrelatedOptions: the letters of options a candidate could rule out without knowing the answer,
                  because they are about another subject or are not the kind of answer the question asks for (for
                  example the question asks for a Map implementation and the option is a database setting). A
                  plausible but wrong answer is not unrelated;
                - giveaway: true if someone who does not know the subject could still pick the right option, because
                  it is the only one that fits the question;
                - ambiguous: true only if an expert could defend more than one option as correct, for example because
                  the question leaves out a fact that decides the answer.
                """.formatted(questions.size(), level.label()));
        for (int i = 0; i < questions.size(); i++) {
            LlmMultipleChoice q = questions.get(i);
            text.append("\nQuestion ").append(i + 1).append('\n');
            if (q.scenario() != null && !q.scenario().isBlank()) {
                text.append("Story:\n").append(q.scenario().strip()).append('\n');
            }
            if (q.code() != null && !q.code().isBlank()) {
                text.append("Code:\n").append(q.code()).append('\n');
            }
            text.append("Question: ").append(q.question() == null ? "" : q.question().strip()).append('\n');
            List<String> choices = options.get(i);
            for (int o = 0; o < choices.size(); o++) {
                text.append(LETTERS.get(o)).append(") ").append(choices.get(o)).append('\n');
            }
        }
        return text.toString();
    }

    static List<List<String>> noFlags(int count) {
        return Collections.nCopies(count, List.of());
    }

    /** The JSON shape the review returns; must stay in sync with {@link AssessmentSchema#review}. */
    record LlmReviews(List<LlmReview> reviews) {
    }

    record LlmReview(String reasoning, String answer, List<String> unrelatedOptions, Boolean giveaway,
                     Boolean ambiguous) {
    }
}
