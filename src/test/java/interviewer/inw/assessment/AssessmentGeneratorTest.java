package interviewer.inw.assessment;

import interviewer.inw.assessment.AssessmentGenerator.LlmCodeQuestion;
import interviewer.inw.assessment.AssessmentGenerator.LlmCodingQuestion;
import interviewer.inw.assessment.AssessmentGenerator.LlmConceptQuestion;
import interviewer.inw.assessment.AssessmentGenerator.LlmStory;
import interviewer.inw.assessment.AssessmentGenerator.LlmStoryQuestion;
import interviewer.inw.assessment.GeneratedAssessment.CodingQuestion;
import interviewer.inw.assessment.GeneratedAssessment.TestCase;
import interviewer.inw.grading.CodeRunner;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Building the hidden tests of a coding question from its reference solution (no LLM involved). */
class AssessmentGeneratorTest {

    private static final String DIVIDE = """
            import java.util.Scanner;

            public class Main {
                static int solve(int a, int b) {
                    return a / b;
                }

                public static void main(String[] args) {
                    Scanner in = new Scanner(System.in);
                    System.out.println(solve(in.nextInt(), in.nextInt()));
                }
            }
            """;

    private final AssessmentGenerator generator = new AssessmentGenerator(null, new CodeRunner());

    @Test
    void expectedOutputsComeFromRunningTheReferenceSolution() {
        // The model's example output is wrong (6 / 3 is 2), "6 3" repeats the example and "1 0" crashes.
        CodingQuestion question = generator.toCodingQuestion(
                coding("6 3", "3", DIVIDE, List.of("10 2", "9 3", "6 3\n", "1 0", "7 7")));

        assertThat(question.exampleOutput()).isEqualTo("2");
        assertThat(question.testCases()).extracting(TestCase::input).containsExactly("6 3", "10 2", "9 3", "7 7");
        assertThat(question.testCases()).extracting(TestCase::expectedOutput).containsExactly("2", "5", "3", "1");
        assertThat(question.referenceSolution()).isEqualTo(DIVIDE);
    }

    @Test
    void aReferenceThatDoesNotCompileGivesNoTests() {
        CodingQuestion question = generator.toCodingQuestion(
                coding("6 3", "2", "public class Main { broken }", List.of("10 2", "9 3", "7 7")));

        assertThat(question.testCases()).isEmpty();
        assertThat(question.exampleOutput()).isEqualTo("2");
    }

    @Test
    void tooFewUsableTestsGiveNoTests() {
        // Only "6 3" and "10 2" run; the rest divide by zero.
        CodingQuestion question = generator.toCodingQuestion(
                coding("6 3", "2", DIVIDE, List.of("10 2", "1 0", "2 0", "3 0")));

        assertThat(question.testCases()).isEmpty();
    }

    @Test
    void testsWhoseOutputsAreAllTheSameGiveNoTests() {
        // Every expected output is 1, so a placeholder "return 1" would pass every test.
        CodingQuestion question = generator.toCodingQuestion(
                coding("3 3", "1", DIVIDE, List.of("5 5", "7 7", "9 9")));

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
                 "code": "", "question": "Why?", "correctAnswer": "A race", "wrongAnswers": ["B", "C", "D"],
                 "explanation": "E"}
                """;
        LlmStoryQuestion question = JsonMapper.builder().build().readValue(json, LlmStoryQuestion.class);

        assertThat(LlmStory.text(question.scenario()))
                .isEqualTo("You work at a bank.\n\nPayments got lost.\n\nLogs.");
    }

    @Test
    void theCodeOfACodeQuestionKeepsItsLinesAndIndentation() {
        String json = """
                {"topic": "Collections", "kind": "predict the output",
                 "code": "List<Integer> xs = new ArrayList<>();\\nfor (int i = 0; i < 3; i++) {\\n    xs.add(i);\\n}\\nSystem.out.println(xs);",
                 "question": "What does this code print?", "correctAnswer": "[0, 1, 2]",
                 "wrongAnswers": ["[1, 2, 3]", "[0, 1]", "3"], "explanation": "E"}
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
    void theSchemaRequiresCodeForCodeQuestionsOnly() {
        String schema = JsonMapper.builder().build().writeValueAsString(AssessmentSchema.schema(ClassicKind.SCENARIO));

        // "required" lists the properties in order, and property order is generation order.
        assertThat(schema)
                .contains("\"required\":[\"storyQuestions\",\"codeQuestions\",\"conceptQuestions\",\"codingQuestion\","
                        + "\"classicQuestion\"]")
                .contains("\"required\":[\"topic\",\"scenario\",\"code\",\"question\",\"correctAnswer\","
                        + "\"wrongAnswers\",\"explanation\"]")
                .contains("\"required\":[\"topic\",\"kind\",\"code\",\"question\",\"correctAnswer\","
                        + "\"wrongAnswers\",\"explanation\"]")
                .contains("\"required\":[\"topic\",\"kind\",\"question\",\"correctAnswer\",\"wrongAnswers\","
                        + "\"explanation\"]")
                .contains("\"required\":[\"setting\",\"situation\",\"details\"]");
        // Only the code questions' snippet has a minimum length.
        assertThat(schema.split("\"minLength\":" + AssessmentSchema.MIN_CODE_LENGTH).length - 1).isEqualTo(1);
        // Stories for the story questions, the coding question and the classic question.
        assertThat(schema.split("\"setting\":").length - 1).isEqualTo(3);
        // The classic question is not scored, so the model writes no expected answer for it.
        assertThat(schema).contains("\"required\":[\"scenario\",\"question\"]").doesNotContain("expectedPoints");
    }

    @Test
    void onlyAScenarioClassicQuestionHasAStory() {
        for (ClassicKind kind : ClassicKind.values()) {
            String schema = JsonMapper.builder().build().writeValueAsString(AssessmentSchema.schema(kind));
            int stories = schema.split("\"setting\":").length - 1;
            assertThat(stories).as(kind.name()).isEqualTo(kind == ClassicKind.SCENARIO ? 3 : 2);
        }
    }

    @Test
    void theClassicStoryIsKeptForScenarioQuestionsOnly() {
        AssessmentGenerator.LlmClassicQuestion llm = new AssessmentGenerator.LlmClassicQuestion(
                new AssessmentGenerator.LlmStory("Setting.", "Situation.", "Details."), " What would you do? ");

        GeneratedAssessment.ClassicQuestion scenario =
                AssessmentGenerator.toClassicQuestion(ClassicKind.SCENARIO, llm);
        assertThat(scenario.scenario()).isEqualTo("Setting.\n\nSituation.\n\nDetails.");
        assertThat(scenario.question()).isEqualTo("What would you do?");

        GeneratedAssessment.ClassicQuestion opinion = AssessmentGenerator.toClassicQuestion(ClassicKind.OPINION, llm);
        assertThat(opinion.kind()).isEqualTo(ClassicKind.OPINION);
        assertThat(opinion.scenario()).isNull();
    }

    @Test
    void questionKindsAlternateStartingWithAShortOne() {
        List<AssessmentGenerator.LlmMultipleChoice> mixed = AssessmentGenerator.mixQuestions(
                List.of(story("S1"), story("S2"), story("S3"), story("S4"), story("S5")),
                List.of(code("C1"), code("C2"), code("C3")),
                List.of(concept("K1"), concept("K2")));

        assertThat(mixed).extracting(AssessmentGenerator.LlmMultipleChoice::question)
                .containsExactly("C1", "S1", "K1", "S2", "C2", "S3", "K2", "S4", "C3", "S5");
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

    @Test
    void theCodingStoryIsKept() {
        CodingQuestion question = generator.toCodingQuestion(
                coding("6 3", "2", "public class Main { broken }", List.of()));

        assertThat(question.scenario()).isEqualTo("You run a shop.\n\nSplit the bill.\n\nUp to 100 people.");
    }

    private static LlmCodeQuestion code(String question) {
        return new LlmCodeQuestion("Java Language", "predict the output", "int x = 1;\nSystem.out.println(x);",
                question, "A", List.of("B", "C", "D"), "E");
    }

    private static LlmConceptQuestion concept(String question) {
        return new LlmConceptQuestion("Collections", "concept check", question, "A", List.of("B", "C", "D"), "E");
    }

    private static LlmStoryQuestion story(String question) {
        return new LlmStoryQuestion("Concurrency", new LlmStory("Setting.", "Situation.", "Details."), "", question,
                "A", List.of("B", "C", "D"), "E");
    }

    private static LlmCodingQuestion coding(String exampleInput, String exampleOutput, String reference,
                                            List<String> testInputs) {
        return new LlmCodingQuestion("Divide", new LlmStory("You run a shop.", "Split the bill.", "Up to 100 people."),
                "Print a / b.", exampleInput, exampleOutput, "1 <= a, b <= 100", "starter", reference, testInputs);
    }
}
