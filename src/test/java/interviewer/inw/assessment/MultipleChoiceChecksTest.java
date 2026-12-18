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
        assertThat(MultipleChoiceChecks.problems(new LlmMultipleChoice("Topic", "predict the output", null, null, "Q?", "10",
                List.of(new LlmWrongAnswer("m", "7")), "E"), false))
                .containsExactly("it needs exactly 3 non-empty wrong answers");
        assertThat(MultipleChoiceChecks.problems(new LlmMultipleChoice("Topic", "predict the output", null, null, "Q?", "10",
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
        LlmMultipleChoice inExplanation = new LlmMultipleChoice("Topic", "predict the output", null, null, "Q?", "10", wrong("7", "8", "9"),
                "Option B is right because x is incremented twice.");
        assertThat(MultipleChoiceChecks.problems(inExplanation, false)).anyMatch(p -> p.contains("letter"));

        LlmMultipleChoice position = new LlmMultipleChoice("Topic", "predict the output", null, null, "Q?", "10", wrong("7", "8", "9"),
                "As the first answer says, x is incremented twice.");
        assertThat(MultipleChoiceChecks.problems(position, false)).anyMatch(p -> p.contains("letter"));

        // "The answer is" and a lowercase "option a" are ordinary text.
        LlmMultipleChoice ordinary = new LlmMultipleChoice("Topic", "predict the output", null, null, "Q?", "10", wrong("7", "8", "9"),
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
        LlmMultipleChoice withCode = new LlmMultipleChoice("Topic", "predict the output", null, "int x = 1;", "Q?", "10",
                wrong("7", "8", "9"), "E");
        assertThat(MultipleChoiceChecks.problems(withCode, true)).isEmpty();
    }

    @Test
    void aFieldFarOverTheSchemaLimitIsAProblemButSmallOvershootIsTolerated() {
        int max = AssessmentSchema.MAX_SHORT;
        assertThat(MultipleChoiceChecks.lengthProblems(question("x".repeat(max + max / 4), "7", "8", "9"))).isEmpty();
        assertThat(MultipleChoiceChecks.problems(question("x".repeat(max * 2), "7", "8", "9"), false))
                .anyMatch(p -> p.contains("the correct answer is far too long"));
        assertThat(MultipleChoiceChecks.problems(question("10", "7", "y".repeat(10_000), "9"), false))
                .anyMatch(p -> p.contains("a wrong answer is far too long"));
    }

    private static LlmMultipleChoice question(String correct, String... wrong) {
        return new LlmMultipleChoice("Topic", "predict the output", null, null, "What does it print?", correct, wrong(wrong), "Because.");
    }

    @Test
    void onlyKindsThatAskWhatIsWrongMayAskIt() {
        assertThat(MultipleChoiceChecks.kindProblems(asking("trace a value", "What is wrong with this code?")))
                .singleElement().asString().contains("it asks what is wrong", "\"trace a value\"", "ask for one value");
        assertThat(MultipleChoiceChecks.kindProblems(asking("predict the output", "Which bug does it have?")))
                .hasSize(1);
        assertThat(MultipleChoiceChecks.kindProblems(asking("compile or run outcome", "How do you fix it?")))
                .hasSize(1);
        assertThat(MultipleChoiceChecks.kindProblems(asking("next step", "What is the most likely cause?")))
                .hasSize(1);
        assertThat(MultipleChoiceChecks.kindProblems(asking("find the bug", "What is wrong with this code?")))
                .isEmpty();
        assertThat(MultipleChoiceChecks.kindProblems(asking("choose the fix", "Which change makes it work correctly?")))
                .isEmpty();
        assertThat(MultipleChoiceChecks.kindProblems(asking("find the cause", "What is the most likely cause?")))
                .isEmpty();
    }

    @Test
    void ordinaryQuestionsOfOtherKindsAreNotFlagged() {
        for (String question : List.of("What does this code print?", "What does calculate(5) return?",
                "What happens when this code is compiled and run?", "What should Maria check first?",
                "Which approach meets all three requirements?", "How many requests per second must the service handle?",
                "Which review comment about Tom's change is correct?", "What will the users see after the deploy?")) {
            assertThat(MultipleChoiceChecks.kindProblems(asking("trace a value", question))).as(question).isEmpty();
        }
        assertThat(MultipleChoiceChecks.kindProblems(asking(null, "What is wrong?"))).isEmpty();
        assertThat(MultipleChoiceChecks.kindProblems(asking("no such kind", "What is wrong?"))).isEmpty();
    }

    @Test
    void wrongAnswersAboutAnotherSubjectAreFlagged() {
        LlmMultipleChoice offTopic = concept("Which Map implementation keeps its keys in insertion order?",
                "LinkedHashMap keeps insertion order", "Add a database index", "Increase the heap size",
                "TreeMap sorts the keys");

        assertThat(MultipleChoiceChecks.unrelatedAnswerProblems(offTopic)).singleElement().asString()
                .contains("about something other than the question",
                        "\"Add a database index\", \"Increase the heap size\"")
                .doesNotContain("TreeMap");
        assertThat(MultipleChoiceChecks.softProblems(offTopic)).hasSize(1);
    }

    @Test
    void nearMissesAndShortValuesAreNotFlagged() {
        assertThat(MultipleChoiceChecks.unrelatedAnswerProblems(concept(
                "Which Map implementation keeps its keys in insertion order?", "LinkedHashMap", "HashMap",
                "TreeMap", "Hashtable"))).isEmpty();
        assertThat(MultipleChoiceChecks.unrelatedAnswerProblems(concept(
                "Which HTTP status code means that a resource was created?", "201 Created", "200 OK",
                "204 No Content", "302 Found"))).isEmpty();
        assertThat(MultipleChoiceChecks.unrelatedAnswerProblems(concept(
                "Which statement about HashMap iteration order is true?",
                "HashMap iteration order is unspecified", "HashMap iterates in insertion order",
                "HashMap iterates keys in sorted order", "HashMap iterates in reverse insertion order"))).isEmpty();
        // Only one unrelated wrong answer: not enough to give the answer away.
        assertThat(MultipleChoiceChecks.unrelatedAnswerProblems(concept(
                "Which Map implementation keeps its keys in insertion order?", "LinkedHashMap keeps insertion order",
                "Add a database index", "TreeMap sorts the keys", "HashMap has no order"))).isEmpty();
    }

    @Test
    void codeQuestionsAreNotCheckedForUnrelatedAnswers() {
        LlmMultipleChoice code = new LlmMultipleChoice("Topic", "compile or run outcome", null,
                "int total = 1;\nSystem.out.println(total);", "What happens when this code is compiled and run?",
                "It prints total 1", List.of(new LlmWrongAnswer("m", "A NullPointerException is thrown"),
                        new LlmWrongAnswer("m", "Compilation fails: missing semicolon"),
                        new LlmWrongAnswer("m", "It prints 0")), "E");

        assertThat(MultipleChoiceChecks.unrelatedAnswerProblems(code)).isEmpty();
    }

    @Test
    void contentWordsSplitIdentifiersAndDropStopWordsAndPlurals() {
        assertThat(MultipleChoiceChecks.contentWords("The HashMap keys are stored in buckets"))
                .containsExactlyInAnyOrder("hashmap", "hash", "map", "key", "stored", "bucket");
    }

    private static LlmMultipleChoice concept(String question, String correct, String... wrong) {
        return new LlmMultipleChoice("Topic", "concept check", null, null, question, correct,
                Arrays.stream(wrong).map(w -> new LlmWrongAnswer("m", w)).toList(), "E");
    }

    private static LlmMultipleChoice asking(String kind, String question) {
        return new LlmMultipleChoice("Topic", kind, null, "int x;", question, "A", List.of(
                new LlmWrongAnswer("m", "B"), new LlmWrongAnswer("m", "C"), new LlmWrongAnswer("m", "D")), "E");
    }

    private static List<LlmWrongAnswer> wrong(String... answers) {
        return Arrays.stream(answers).map(a -> new LlmWrongAnswer("thinks " + a, a)).toList();
    }
}
