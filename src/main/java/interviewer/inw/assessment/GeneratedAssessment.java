package interviewer.inw.assessment;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * An assessment as stored and graded by the server. Built by {@link AssessmentGenerator} from the LLM output,
 * which has a slightly different shape (see {@link AssessmentSchema}).
 */
public record GeneratedAssessment(
        List<MultipleChoiceQuestion> multipleChoiceQuestions,
        CodeReviewQuestion codeReview,
        DesignQuestion design
) implements Serializable {

    /**
     * The order the candidate sees the ten multiple-choice questions in, the same for generated and bank-built
     * assessments: code, story, concept, story, code, story, concept, code, concept, concept.
     */
    public static <T> List<T> interleave(List<T> stories, List<T> code, List<T> concepts) {
        return alternate(alternate(code, concepts), stories);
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

    /**
     * {@code scenario} (the story) and {@code code} (a code snippet) are null when the question has none.
     */
    public record MultipleChoiceQuestion(
            String topic,
            String scenario,
            String code,
            String question,
            List<String> options,
            int correctOptionIndex,
            String explanation
    ) implements Serializable {
    }

    /**
     * A piece of code to review, with the issues planted in it. {@code issues} are only used for grading and shown
     * after grading; they are never sent to the browser while the assessment runs.
     *
     * @param topic   one of the fixed topics, for the learning page
     * @param context what the code is for, addressed to the candidate
     */
    public record CodeReviewQuestion(
            String topic,
            String title,
            String context,
            String code,
            List<ReviewIssue> issues,
            String aiPrompt
    ) implements Serializable {

        /** Questions stored before the AI-prompt field existed have none (null). */
        public CodeReviewQuestion(String topic, String title, String context, String code, List<ReviewIssue> issues) {
            this(topic, title, context, code, issues, null);
        }
    }

    /**
     * An issue planted in the review code.
     *
     * @param category one of {@code AssessmentSchema.ISSUE_CATEGORIES}, such as BUG or SECURITY
     * @param location the method or field it is in, as named in the code
     */
    public record ReviewIssue(String category, String location, String description, String fix, String promptGap)
            implements Serializable {

        /** An issue without a prompt gap, as stored before that field existed. */
        public ReviewIssue(String category, String location, String description, String fix) {
            this(category, location, description, fix, null);
        }
    }

    /**
     * An architecture design question. {@code rubric} is only used for grading and shown after grading.
     *
     * @param topic one of the fixed topics, for the learning page
     */
    public record DesignQuestion(
            String topic,
            String title,
            String scenario,
            List<String> requirements,
            List<RubricItem> rubric
    ) implements Serializable {
    }

    /** One point a good design answer covers; {@code weight} is 1 (nice to have) to 3 (essential). */
    public record RubricItem(String point, int weight) implements Serializable {
    }
}
