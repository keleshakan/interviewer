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
        List<CodingQuestion> codingQuestions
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
     * A LeetCode-style problem: the candidate implements one method of {@code class Solution}. The hidden
     * {@code harness} ({@code public class Main}) reads one parameter per input line, calls the solution and prints
     * the result (see {@code JudgeProgram}). {@code harness}, {@code referenceSolution} and {@code testCases} are
     * only used for grading and never sent to the browser. {@code testCases} is empty when no reliable tests could be
     * built; the AI review then also judges correctness.
     *
     * @param difficulty     "Easy", "Medium" or "Medium-hard", from the level
     * @param parameterNames the method's parameter names, one per input line, for showing the examples
     */
    public record CodingQuestion(
            String title,
            String difficulty,
            String description,
            List<String> parameterNames,
            List<Example> examples,
            String constraints,
            String starterCode,
            String harness,
            String referenceSolution,
            List<TestCase> testCases
    ) implements Serializable {
    }

    /** An example shown with the problem: {@code input} has one parameter per line, in LeetCode notation. */
    public record Example(String input, String output) implements Serializable {
    }

    /** A hidden test: {@code expectedOutput} is what the reference solution printed for {@code input}. */
    public record TestCase(String input, String expectedOutput) implements Serializable {
    }
}
