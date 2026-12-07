package interviewer.inw.assessment;

import java.io.Serializable;
import java.util.List;

/** The JSON shape the LLM must return; must stay in sync with {@link AssessmentSchema}. */
public record GeneratedAssessment(
        List<MultipleChoiceQuestion> multipleChoiceQuestions,
        CodingQuestion codingQuestion,
        ClassicQuestion classicQuestion
) implements Serializable {

    public record MultipleChoiceQuestion(
            String topic,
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
