package interviewer.inw.assessment;

import interviewer.inw.assessment.AssessmentGenerator.LlmCodeQuestion;
import interviewer.inw.assessment.AssessmentGenerator.LlmCodeReview;
import interviewer.inw.assessment.AssessmentGenerator.LlmConceptQuestion;
import interviewer.inw.assessment.AssessmentGenerator.LlmDesign;
import interviewer.inw.assessment.AssessmentGenerator.LlmReviewIssue;
import interviewer.inw.assessment.AssessmentGenerator.LlmRubricItem;
import interviewer.inw.assessment.AssessmentGenerator.LlmStory;
import interviewer.inw.assessment.AssessmentGenerator.LlmStoryQuestion;
import interviewer.inw.assessment.AssessmentGenerator.LlmWrongAnswer;
import interviewer.inw.assessment.GeneratedAssessment.CodeReviewQuestion;
import interviewer.inw.assessment.GeneratedAssessment.DesignQuestion;
import interviewer.inw.assessment.GeneratedAssessment.ReviewIssue;
import interviewer.inw.assessment.GeneratedAssessment.RubricItem;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Building the questions from the model's output: checks, schemas, mixing and shuffling (no LLM involved). */
class AssessmentGeneratorTest {

    /** Code under review: the planted issues sit in findByName and in the loop of total. */
    private static final String REVIEW_CODE = """
            class OrderService {
                List<Order> findByName(String name) {
                    return jdbc.query("SELECT * FROM orders WHERE name = '" + name + "'", mapper);
                }

                long total(List<Order> orders) {
                    long sum = 0;
                    for (Order o : orders) sum += o.amount();
                    return sum;
                }
            }
            """;

    @Test
    void aCodeReviewKeepsTheIssuesWhoseLocationIsInTheCode() {
        CodeReviewQuestion question = AssessmentGenerator.toCodeReview(new LlmCodeReview("spring & hibernate",
                " Order lookup ", "You review a service.", java.util.Arrays.asList(
                        new LlmReviewIssue("SECURITY", "findByName", " SQL built from input. ", "Bind it."),
                        new LlmReviewIssue("PERFORMANCE", "total", "Loops twice.", null),
                        new LlmReviewIssue("STYLE", "findByName", "Odd name.", "Rename."),
                        new LlmReviewIssue("BUG", "refund", "Not in the code.", "x"),
                        null),
                "```java\n" + REVIEW_CODE + "```"));

        assertThat(question.topic()).isEqualTo("Spring & Hibernate");
        assertThat(question.title()).isEqualTo("Order lookup");
        assertThat(question.code()).isEqualTo(REVIEW_CODE.strip());
        assertThat(question.issues()).containsExactly(
                new ReviewIssue("SECURITY", "findByName", "SQL built from input.", "Bind it."),
                new ReviewIssue("PERFORMANCE", "total", "Loops twice.", ""),
                // An unknown category counts as a bug.
                new ReviewIssue("BUG", "findByName", "Odd name.", "Rename."));
    }

    @Test
    void theAiPromptAndThePromptGapsAreStoredAndTheNewCategoriesPass() {
        CodeReviewQuestion question = AssessmentGenerator.toCodeReview(new LlmCodeReview("Spring Framework", "T", "C",
                List.of(new LlmReviewIssue("API_MISUSE", "findByName", "d", "f", " Say the input is untrusted. "),
                        new LlmReviewIssue("EDGE_CASE", "total", "d", "f", "x".repeat(500))),
                REVIEW_CODE, " Write an order service with Spring JDBC. "));

        assertThat(question.aiPrompt()).isEqualTo("Write an order service with Spring JDBC.");
        assertThat(question.issues()).extracting(ReviewIssue::category).containsExactly("API_MISUSE", "EDGE_CASE");
        assertThat(question.issues().get(0).promptGap()).isEqualTo("Say the input is untrusted.");
        // Too long: cut, the question stays.
        assertThat(question.issues().get(1).promptGap()).hasSize(AssessmentSchema.MAX_PROMPT_GAP);
    }

    @Test
    void aReplyWithoutOrWithTooLongSoftFieldsStillMakesAQuestion() {
        CodeReviewQuestion without = AssessmentGenerator.toCodeReview(new LlmCodeReview("Spring Framework", "T", "C",
                List.of(new LlmReviewIssue("BUG", "findByName", "d", "f", " "),
                        new LlmReviewIssue("BUG", "total", "d", "f", null)), REVIEW_CODE, null));
        assertThat(without.aiPrompt()).isEmpty();
        assertThat(without.issues()).extracting(ReviewIssue::promptGap).containsOnlyNulls();

        CodeReviewQuestion longPrompt = AssessmentGenerator.toCodeReview(new LlmCodeReview("Spring Framework", "T",
                "C", List.of(new LlmReviewIssue("BUG", "findByName", "d", "f"), new LlmReviewIssue("BUG", "total",
                "d", "f")), REVIEW_CODE, "p".repeat(900)));
        assertThat(longPrompt.aiPrompt()).hasSize(AssessmentSchema.MAX_AI_PROMPT);
    }

    @Test
    void anOldStoredReviewWithoutTheNewFieldsStillLoadsAndKeepsWorking() {
        String old = "{\"topic\":\"Spring\",\"title\":\"T\",\"context\":\"C\",\"code\":\"class A {}\","
                + "\"issues\":[{\"category\":\"BUG\",\"location\":\"A\",\"description\":\"d\",\"fix\":\"f\"}]}";

        CodeReviewQuestion loaded = JsonMapper.builder().build().readValue(old, CodeReviewQuestion.class);

        assertThat(loaded.aiPrompt()).isNull();
        assertThat(loaded.issues()).containsExactly(new ReviewIssue("BUG", "A", "d", "f"));
        assertThat(loaded.issues().getFirst().promptGap()).isNull();
    }

    @Test
    void aCodeReviewWithTooFewFindableIssuesOrNoCodeIsRejected() {
        assertThatThrownBy(() -> AssessmentGenerator.toCodeReview(new LlmCodeReview("Spring Framework", "T", "C",
                List.of(new LlmReviewIssue("BUG", "findByName", "d", "f"), new LlmReviewIssue("BUG", "nowhere", "d", "f")),
                REVIEW_CODE))).isInstanceOf(AssessmentGenerationException.class);
        assertThatThrownBy(() -> AssessmentGenerator.toCodeReview(new LlmCodeReview("Spring Framework", "T", "C",
                List.of(), " "))).isInstanceOf(AssessmentGenerationException.class);
        assertThatThrownBy(() -> AssessmentGenerator.toCodeReview(null))
                .isInstanceOf(AssessmentGenerationException.class);
    }

    @Test
    void codeFarOverTheLimitIsRejected() {
        String huge = REVIEW_CODE + "// padding\n".repeat(AssessmentSchema.MAX_REVIEW_CODE);
        assertThatThrownBy(() -> AssessmentGenerator.toCodeReview(new LlmCodeReview("Spring Framework", "T", "C",
                List.of(new LlmReviewIssue("BUG", "findByName", "d", "f"), new LlmReviewIssue("BUG", "total", "d", "f")),
                huge))).isInstanceOf(AssessmentGenerationException.class);
    }

    @Test
    void aDesignClampsTheWeightsAndDropsEmptyRubricPoints() {
        DesignQuestion question = AssessmentGenerator.toDesign(new LlmDesign("Architecture", "URL shortener",
                "You design a URL shortener.", List.of("Short links", " ", "Many reads"), List.of(
                        new LlmRubricItem("Caches hot links", 3), new LlmRubricItem("Picks a key scheme", 9),
                        new LlmRubricItem("Handles expiry", 0), new LlmRubricItem("Explains storage", null),
                        new LlmRubricItem(" ", 2), new LlmRubricItem("Counts clicks asynchronously", 1))));

        assertThat(question.requirements()).containsExactly("Short links", "Many reads");
        assertThat(question.rubric()).containsExactly(new RubricItem("Caches hot links", 3),
                new RubricItem("Picks a key scheme", 3), new RubricItem("Handles expiry", 1),
                new RubricItem("Explains storage", 2), new RubricItem("Counts clicks asynchronously", 1));
    }

    @Test
    void aDesignWithTooSmallARubricIsRejected() {
        assertThatThrownBy(() -> AssessmentGenerator.toDesign(new LlmDesign("Architecture", "T", "S",
                List.of("r"), List.of(new LlmRubricItem("one", 1), new LlmRubricItem("two", 2)))))
                .isInstanceOf(AssessmentGenerationException.class);
        assertThatThrownBy(() -> AssessmentGenerator.toDesign(new LlmDesign("Architecture", "T", " ",
                List.of("r"), List.of()))).isInstanceOf(AssessmentGenerationException.class);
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
    void theReviewSchemaWritesTheIssuesBeforeTheCodeAndTheDesignSchemaTheRubricLast() {
        JsonMapper json = JsonMapper.builder().build();
        String review = json.writeValueAsString(AssessmentSchema.codeReview(4));
        String design = json.writeValueAsString(AssessmentSchema.design());

        assertThat(review).contains("\"required\":[\"topic\",\"title\",\"context\",\"aiPrompt\",\"issues\",\"code\"]")
                .contains("\"required\":[\"category\",\"location\",\"description\",\"fix\",\"promptGap\"]")
                .contains("\"minItems\":4,\"maxItems\":4");
        assertThat(design).contains("\"required\":[\"topic\",\"title\",\"scenario\",\"requirements\",\"rubric\"]")
                .contains("\"required\":[\"point\",\"weight\"]");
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
}
