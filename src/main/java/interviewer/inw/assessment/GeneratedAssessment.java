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

    public record MultipleChoiceQuestion(
            String topic,
            String scenario,
            String question,
            List<String> options,
            int correctOptionIndex,
            String explanation
    ) implements Serializable {
    }

    public record CodingQuestion(
            String title,
            String description,
            String exampleInput,
            String exampleOutput,
            String constraints,
            String starterCode
    ) implements Serializable {
    }

    public record ClassicQuestion(
            String question,
            List<String> expectedPoints
    ) implements Serializable {
    }
}
