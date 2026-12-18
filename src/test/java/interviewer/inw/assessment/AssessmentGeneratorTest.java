package interviewer.inw.assessment;

import interviewer.inw.assessment.AssessmentGenerator.LlmCodeQuestion;
import interviewer.inw.assessment.AssessmentGenerator.LlmCodingQuestion;
import interviewer.inw.assessment.AssessmentGenerator.LlmConceptQuestion;
import interviewer.inw.assessment.AssessmentGenerator.LlmExample;
import interviewer.inw.assessment.AssessmentGenerator.LlmStory;
import interviewer.inw.assessment.AssessmentGenerator.LlmStoryQuestion;
import interviewer.inw.assessment.AssessmentGenerator.LlmWrongAnswer;
import interviewer.inw.assessment.GeneratedAssessment.CodingQuestion;
import interviewer.inw.assessment.GeneratedAssessment.Example;
import interviewer.inw.assessment.GeneratedAssessment.TestCase;
import interviewer.inw.grading.CodeRunner;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** Building the questions from the model's output: hidden tests, schemas, mixing and shuffling (no LLM involved). */
class AssessmentGeneratorTest {

    /** The reference solution: only class Solution, as the candidate writes it. */
    private static final String DIVIDE = """
            class Solution {
                public int divide(int a, int b) {
                    return a / b;
                }
            }
            """;

    /** The hidden harness: one parameter per input line, read with the server's Judge helper. */
    private static final String HARNESS = """
            public class Main {
                public static void main(String[] args) {
                    int a = Judge.readInt();
                    int b = Judge.readInt();
                    Judge.print(new Solution().divide(a, b));
                }
            }
            """;

    private final AssessmentGenerator generator = new AssessmentGenerator(null, new CodeRunner(), false);

    @Test
    void expectedOutputsComeFromRunningTheReferenceSolution() {
        // The model's first example output is wrong (6 / 3 is 2), "6\n3" repeats it and "1\n0" crashes.
        CodingQuestion question = generator.toCodingQuestion(coding(
                List.of(new LlmExample("6\n3", "3"), new LlmExample("8\n2", "4")), DIVIDE,
                List.of("10\n2", "9\n3", "6\n3\n", "1\n0", "7\n7")), "Easy");

        assertThat(question.examples()).containsExactly(new Example("6\n3", "2"), new Example("8\n2", "4"));
        assertThat(question.testCases()).extracting(TestCase::input)
                .containsExactly("6\n3", "8\n2", "10\n2", "9\n3", "7\n7");
        assertThat(question.testCases()).extracting(TestCase::expectedOutput).containsExactly("2", "4", "5", "3", "1");
        assertThat(question.referenceSolution()).isEqualTo(DIVIDE.strip());
        assertThat(question.harness()).isEqualTo(HARNESS.strip());
        assertThat(question.difficulty()).isEqualTo("Easy");
        assertThat(question.parameterNames()).containsExactly("a", "b");
    }

    @Test
    void anExampleTheReferenceFailsOnIsDropped() {
        CodingQuestion question = generator.toCodingQuestion(coding(
                List.of(new LlmExample("6\n3", "2"), new LlmExample("1\n0", "0")), DIVIDE,
                List.of("10\n2", "9\n3", "7\n7")), "Easy");

        assertThat(question.examples()).containsExactly(new Example("6\n3", "2"));
    }

    @Test
    void aReferenceThatDoesNotCompileGivesNoTestsButKeepsTheExamples() {
        CodingQuestion question = generator.toCodingQuestion(coding(
                List.of(new LlmExample("6\n3", "2")), "class Solution { broken }",
                List.of("10\n2", "9\n3", "7\n7")), "Easy");

        assertThat(question.testCases()).isEmpty();
        assertThat(question.examples()).containsExactly(new Example("6\n3", "2"));
    }

    @Test
    void aReferenceUsingABlockedApiIsNotRunAndGivesNoTests() {
        String deleting = DIVIDE.replace("return a / b;", "new java.io.File(\"x\").delete(); return a / b;");

        CodingQuestion question = generator.toCodingQuestion(coding(
                List.of(new LlmExample("6\n3", "2")), deleting, List.of("10\n2", "9\n3", "7\n7")), "Easy");

        assertThat(question.testCases()).isEmpty();
        assertThat(question.examples()).containsExactly(new Example("6\n3", "2"));
    }

    @Test
    void tooFewUsableTestsGiveNoTests() {
        // Only "6 3" and "10 2" run; the rest divide by zero.
        CodingQuestion question = generator.toCodingQuestion(coding(
                List.of(new LlmExample("6\n3", "2")), DIVIDE, List.of("10\n2", "1\n0", "2\n0", "3\n0")), "Easy");

        assertThat(question.testCases()).isEmpty();
    }

    @Test
    void testsWhoseOutputsAreAllTheSameGiveNoTests() {
        // Every expected output is 1, so a placeholder "return 1" would pass every test.
        CodingQuestion question = generator.toCodingQuestion(coding(
                List.of(new LlmExample("3\n3", "1")), DIVIDE, List.of("5\n5", "7\n7", "9\n9")), "Easy");

        assertThat(question.testCases()).isEmpty();
    }

    @Test
    void storyParagraphsAreJoinedWithBlankLines() {
        assertThat(LlmStory.text(new LlmStory(" You work at a bank. ", "A batch job failed.", "The log shows:\nNPE")))
                .isEqualTo("You work at a bank.\n\nA batch job failed.\n\nThe log shows:\nNPE");
        assertThat(LlmStory.text(new LlmStory("Only a setting.", " ", null))).isEqualTo("Only a setting.");
        assertThat(LlmStory.text(null)).isNull();
    }

    @Test
    void modelOutputWithStoryParagraphsMapsToTheRecords() {
        // Same mapper setup as LlmClient.
        String json = """
                {"topic": "Concurrency",
                 "scenario": {"setting": "You work at a bank.", "situation": "Payments got lost.", "details": "Logs."},
                 "code": "", "question": "Why?", "answerFormat": "a cause", "explanation": "E",
                 "correctAnswer": "A race",
                 "wrongAnswers": [{"mistake": "m1", "answer": "B"}, {"mistake": "m2", "answer": "C"},
                                  {"mistake": "m3", "answer": "D"}]}
                """;
        LlmStoryQuestion question = JsonMapper.builder().build().readValue(json, LlmStoryQuestion.class);

        assertThat(LlmStory.text(question.scenario()))
                .isEqualTo("You work at a bank.\n\nPayments got lost.\n\nLogs.");
        assertThat(question.wrongAnswers()).containsExactly(new LlmWrongAnswer("m1", "B"),
                new LlmWrongAnswer("m2", "C"), new LlmWrongAnswer("m3", "D"));
    }

    @Test
    void theCodeOfACodeQuestionKeepsItsLinesAndIndentation() {
        String json = """
                {"topic": "Collections", "kind": "predict the output",
                 "code": "List<Integer> xs = new ArrayList<>();\\nfor (int i = 0; i < 3; i++) {\\n    xs.add(i);\\n}\\nSystem.out.println(xs);",
                 "question": "What does this code print?", "answerFormat": "the printed output", "explanation": "E",
                 "correctAnswer": "[0, 1, 2]",
                 "wrongAnswers": [{"mistake": "m", "answer": "[1, 2, 3]"}, {"mistake": "m", "answer": "[0, 1]"},
                                  {"mistake": "m", "answer": "3"}]}
                """;
        LlmCodeQuestion question = JsonMapper.builder().build().readValue(json, LlmCodeQuestion.class);

        List<AssessmentGenerator.LlmMultipleChoice> mixed =
                AssessmentGenerator.mixQuestions(List.of(), List.of(question), List.of());

        assertThat(mixed.getFirst().code()).isEqualTo("""
                List<Integer> xs = new ArrayList<>();
                for (int i = 0; i < 3; i++) {
                    xs.add(i);
                }
                System.out.println(xs);""");
        assertThat(mixed.getFirst().scenario()).isNull();
    }

    @Test
    void theModelReasonsBeforeItAnswersAndWritesEachWrongAnswerFromAMistake() {
        String schema = JsonMapper.builder().build().writeValueAsString(AssessmentSchema.multipleChoice(5, 3, 2));

        // "required" lists the properties in order, and property order is generation order.
        assertThat(schema)
                .contains("\"required\":[\"storyQuestions\",\"codeQuestions\",\"conceptQuestions\"]")
                .contains("\"required\":[\"topic\",\"kind\",\"scenario\",\"code\",\"question\",\"answerFormat\","
                        + "\"explanation\",\"correctAnswer\",\"wrongAnswers\"]")
                .contains("\"required\":[\"topic\",\"kind\",\"code\",\"question\",\"answerFormat\","
                        + "\"explanation\",\"correctAnswer\",\"wrongAnswers\"]")
                .contains("\"required\":[\"topic\",\"kind\",\"question\",\"answerFormat\",\"explanation\","
                        + "\"correctAnswer\",\"wrongAnswers\"]")
                .contains("\"required\":[\"mistake\",\"answer\"]")
                .contains("\"required\":[\"setting\",\"situation\",\"details\"]")
                .doesNotContain("codingQuestions");
        // Only the code questions' snippet has a minimum length.
        assertThat(schema.split("\"minLength\":" + AssessmentSchema.MIN_CODE_LENGTH).length - 1).isEqualTo(1);
        assertThat(schema.split("\"setting\":").length - 1).isEqualTo(1);
    }

    @Test
    void aRewriteAsksOnlyForTheGroupsItNeeds() {
        String schema = JsonMapper.builder().build().writeValueAsString(AssessmentSchema.multipleChoice(0, 1, 0));

        assertThat(schema).contains("\"required\":[\"codeQuestions\"]")
                .contains("\"minItems\":1,\"maxItems\":1")
                .doesNotContain("storyQuestions").doesNotContain("conceptQuestions");
    }

    @Test
    void theCodingSchemaHasNoStory() {
        String schema = JsonMapper.builder().build().writeValueAsString(AssessmentSchema.coding(2));

        assertThat(schema).contains("\"required\":[\"title\",\"description\",\"parameterNames\",\"examples\","
                + "\"constraints\",\"starterCode\",\"referenceSolution\",\"harness\",\"testInputs\"]");
        assertThat(schema).doesNotContain("\"setting\":").doesNotContain("classicQuestion")
                .doesNotContain("storyQuestions");
    }

    @Test
    void theCorrectIndexAlwaysPointsAtTheCorrectAnswerAfterShuffling() {
        Set<Integer> positions = new HashSet<>();
        for (int run = 0; run < 40; run++) {
            GeneratedAssessment.MultipleChoiceQuestion q = AssessmentGenerator.shuffleOptions(
                    List.of(story("Q").toMultipleChoice())).getFirst();

            assertThat(q.options()).containsExactlyInAnyOrder("A", "B", "C", "D");
            assertThat(q.options().get(q.correctOptionIndex())).isEqualTo("A");
            positions.add(q.correctOptionIndex());
        }
        assertThat(positions).hasSizeGreaterThan(1);
    }

    @Test
    void questionKindsAlternateStartingWithAShortOne() {
        List<AssessmentGenerator.LlmMultipleChoice> mixed = AssessmentGenerator.mixQuestions(
                List.of(story("S1"), story("S2"), story("S3")),
                List.of(code("C1"), code("C2"), code("C3")),
                List.of(concept("K1"), concept("K2"), concept("K3"), concept("K4")));

        assertThat(mixed).extracting(AssessmentGenerator.LlmMultipleChoice::question)
                .containsExactly("C1", "S1", "K1", "S2", "C2", "S3", "K2", "C3", "K3", "K4");
        assertThat(mixed.get(0).code()).isEqualTo("int x = 1;\nSystem.out.println(x);");
        assertThat(mixed.get(1).scenario()).isEqualTo("Setting.\n\nSituation.\n\nDetails.");
        // An empty code field means the story has no code.
        assertThat(mixed.get(1).code()).isNull();
        assertThat(mixed.get(2).code()).isNull();
        assertThat(mixed.get(2).scenario()).isNull();
    }

    @Test
    void cleanCodeRemovesFencesAndRepairsDoubleEscapedLineBreaks() {
        assertThat(AssessmentGenerator.cleanCode("```java\nint x = 1;\n    x++;\n```\n")).isEqualTo("int x = 1;\n    x++;");
        assertThat(AssessmentGenerator.cleanCode("int x = 1;\\nx++;")).isEqualTo("int x = 1;\nx++;");
        assertThat(AssessmentGenerator.cleanCode("\n\n    indented();")).isEqualTo("    indented();");
        // A real line break means \n inside a string literal stays as written.
        assertThat(AssessmentGenerator.cleanCode("print(\"a\\n\");\nx++;")).isEqualTo("print(\"a\\n\");\nx++;");
        assertThat(AssessmentGenerator.cleanCode("  ")).isNull();
        assertThat(AssessmentGenerator.cleanCode("```\n```")).isNull();
        assertThat(AssessmentGenerator.cleanCode(null)).isNull();
    }

    private static LlmCodeQuestion code(String question) {
        return new LlmCodeQuestion("Java Language", "predict the output", "int x = 1;\nSystem.out.println(x);",
                question, "the printed output", "E", "A", WRONG);
    }

    private static LlmConceptQuestion concept(String question) {
        return new LlmConceptQuestion("Collections", "concept check", question, "a statement", "E", "A", WRONG);
    }

    private static LlmStoryQuestion story(String question) {
        return new LlmStoryQuestion("Concurrency", "next step", new LlmStory("Setting.", "Situation.", "Details."), "", question,
                "a cause", "E", "A", WRONG);
    }

    private static final List<LlmWrongAnswer> WRONG = List.of(new LlmWrongAnswer("thinks B", "B"),
            new LlmWrongAnswer("thinks C", "C"), new LlmWrongAnswer("thinks D", "D"));

    @Test
    void aCodingFieldFarOverTheSchemaLimitIsAProblem() {
        LlmCodingQuestion ok = coding(List.of(new LlmExample("6\n3", "2")), DIVIDE, List.of("6\n3"));
        assertThat(AssessmentGenerator.codingLengthProblems(ok)).isEmpty();

        LlmCodingQuestion stuck = coding(List.of(new LlmExample("6\n3", "2")), DIVIDE,
                List.of("12345\n".repeat(2000)));
        assertThat(AssessmentGenerator.codingLengthProblems(stuck)).anyMatch(p -> p.contains("a test input"));
    }

    private static LlmCodingQuestion coding(List<LlmExample> examples, String reference, List<String> testInputs) {
        return new LlmCodingQuestion("Divide", "Return a divided by b.", List.of("a", "b"), examples,
                "1 <= a, b <= 100", "class Solution {}", reference, HARNESS, testInputs);
    }
}
