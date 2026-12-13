package interviewer.inw.assessment;

import interviewer.inw.assessment.AssessmentGenerator.LlmMultipleChoice;
import interviewer.inw.assessment.AssessmentGenerator.LlmWrongAnswer;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MultipleChoiceChecksTest {

    @Test
    void aCleanQuestionHasNoProblems() {
        assertThat(MultipleChoiceChecks.problems(question("10", "7", "8", "9"), false)).isEmpty();
        assertThat(MultipleChoiceChecks.problems(question("It prints 3", "It prints 2", "It prints 4",
                "It does not compile"), false)).isEmpty();
    }

    @Test
    void wrongAnswersMustBeThreeDistinctNonEmptyAnswers() {
        assertThat(MultipleChoiceChecks.problems(question("10", "7", "7", "9"), false))
                .containsExactly("two of its answers are the same");
        assertThat(MultipleChoiceChecks.problems(question("10", "7", " 10 ", "9"), false))
                .containsExactly("two of its answers are the same");
        assertThat(MultipleChoiceChecks.problems(question("10", "7", " ", "9"), false))
                .containsExactly("it needs exactly 3 non-empty wrong answers");
        assertThat(MultipleChoiceChecks.problems(new LlmMultipleChoice("Topic", null, null, "Q?", "10",
                List.of(new LlmWrongAnswer("m", "7")), "E"), false))
                .containsExactly("it needs exactly 3 non-empty wrong answers");
        assertThat(MultipleChoiceChecks.problems(new LlmMultipleChoice("Topic", null, null, "Q?", "10",
                Arrays.asList(null, null, null), "E"), false))
                .containsExactly("it needs exactly 3 non-empty wrong answers");
        assertThat(MultipleChoiceChecks.problems(question("", "7", "8", "9"), false))
                .containsExactly("the correct answer is empty");
    }

    @Test
    void catchAllAnswersAreRejected() {
        assertThat(MultipleChoiceChecks.problems(question("10", "7", "8", "All of the above"), false))
                .anyMatch(p -> p.contains("catch-all"));
        assertThat(MultipleChoiceChecks.problems(question("None of these", "7", "8", "9"), false))
                .anyMatch(p -> p.contains("catch-all"));
        assertThat(MultipleChoiceChecks.problems(question("10", "7", "8", "Both A and B"), false))
                .anyMatch(p -> p.contains("catch-all"));
        // "Both" about the code itself is a normal answer.
        assertThat(MultipleChoiceChecks.problems(question("Both threads print 1", "Only the first thread prints 1",
                "Only the second thread prints 1", "Neither thread prints anything"), false)).isEmpty();
    }

    @Test
    void lettersAndPositionsAreRejectedBecauseTheAnswersAreShuffled() {
        LlmMultipleChoice inExplanation = new LlmMultipleChoice("Topic", null, null, "Q?", "10", wrong("7", "8", "9"),
                "Option B is right because x is incremented twice.");
        assertThat(MultipleChoiceChecks.problems(inExplanation, false)).anyMatch(p -> p.contains("letter"));

        LlmMultipleChoice position = new LlmMultipleChoice("Topic", null, null, "Q?", "10", wrong("7", "8", "9"),
                "As the first answer says, x is incremented twice.");
        assertThat(MultipleChoiceChecks.problems(position, false)).anyMatch(p -> p.contains("letter"));

        // "The answer is" and a lowercase "option a" are ordinary text.
        LlmMultipleChoice ordinary = new LlmMultipleChoice("Topic", null, null, "Q?", "10", wrong("7", "8", "9"),
                "The answer is 10 because x is incremented twice; the option a user picks does not matter.");
        assertThat(MultipleChoiceChecks.problems(ordinary, false)).isEmpty();
    }

    @Test
    void aMuchLongerCorrectAnswerGivesItselfAway() {
        String detailed = "It throws a ConcurrentModificationException because the list is modified while the "
                + "for-each loop iterates over it";
        assertThat(MultipleChoiceChecks.problems(question(detailed, "It prints 1", "It prints 2", "It loops"), false))
                .anyMatch(p -> p.contains("gives it away"));
        assertThat(MultipleChoiceChecks.problems(question(detailed, "It prints the list without the removed element",
                "It removes every element and prints an empty list", "It skips one element and prints the rest"),
                false)).isEmpty();
        // Short answers may differ a lot in length.
        assertThat(MultipleChoiceChecks.problems(question("[0, 1, 2]", "3", "0", "1"), false)).isEmpty();
    }

    @Test
    void aCodeQuestionNeedsItsCode() {
        assertThat(MultipleChoiceChecks.problems(question("10", "7", "8", "9"), true))
                .containsExactly("the code snippet is missing");
        LlmMultipleChoice withCode = new LlmMultipleChoice("Topic", null, "int x = 1;", "Q?", "10",
                wrong("7", "8", "9"), "E");
        assertThat(MultipleChoiceChecks.problems(withCode, true)).isEmpty();
    }

    private static LlmMultipleChoice question(String correct, String... wrong) {
        return new LlmMultipleChoice("Topic", null, null, "What does it print?", correct, wrong(wrong), "Because.");
    }

    private static List<LlmWrongAnswer> wrong(String... answers) {
        return Arrays.stream(answers).map(a -> new LlmWrongAnswer("thinks " + a, a)).toList();
    }
}
