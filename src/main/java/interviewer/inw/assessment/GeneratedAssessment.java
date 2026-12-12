package interviewer.inw.assessment;

import java.io.Serializable;
import java.util.List;

/**
 * An assessment as stored and graded by the server. Built by {@link AssessmentGenerator} from the LLM output,
 * which has a slightly different shape (see {@link AssessmentSchema}).
 */
public record GeneratedAssessment(
        List<MultipleChoiceQuestion> multipleChoiceQuestions,
        CodingQuestion codingQuestion,
        ClassicQuestion classicQuestion
) implements Serializable {

    /** {@code scenario} (the story) and {@code code} (a code snippet) are null when the question has none. */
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
     * A program that reads standard input and writes standard output. {@code referenceSolution} and
     * {@code testCases} are only used for grading and never sent to the browser. {@code testCases} is empty when
     * no reliable tests could be built; the AI review then also judges correctness.
     */
    public record CodingQuestion(
            String title,
            String scenario,
            String description,
            String exampleInput,
            String exampleOutput,
            String constraints,
            String starterCode,
            String referenceSolution,
            List<TestCase> testCases
    ) implements Serializable {
    }

    /** A hidden test: {@code expectedOutput} is what the reference solution printed for {@code input}. */
    public record TestCase(String input, String expectedOutput) implements Serializable {
    }

    /**
     * An open-ended question answered in prose. It is not scored, so there is no expected answer.
     * {@code scenario} is the story of a {@link ClassicKind#SCENARIO} question and null for the other kinds.
     */
    public record ClassicQuestion(
            ClassicKind kind,
            String scenario,
            String question
    ) implements Serializable {
    }
}
