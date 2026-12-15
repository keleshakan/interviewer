package interviewer.inw.assessment;

import interviewer.inw.assessment.AssessmentGenerator.LlmCodeQuestion;
import interviewer.inw.assessment.AssessmentGenerator.LlmCodingQuestion;
import interviewer.inw.assessment.AssessmentGenerator.LlmCodingSet;
import interviewer.inw.assessment.AssessmentGenerator.LlmConceptQuestion;
import interviewer.inw.assessment.AssessmentGenerator.LlmExample;
import interviewer.inw.assessment.AssessmentGenerator.LlmMultipleChoiceSet;
import interviewer.inw.assessment.AssessmentGenerator.LlmStory;
import interviewer.inw.assessment.AssessmentGenerator.LlmStoryQuestion;
import interviewer.inw.assessment.AssessmentGenerator.LlmWrongAnswer;
import interviewer.inw.assessment.GeneratedAssessment.MultipleChoiceQuestion;
import interviewer.inw.assessment.QuestionReviewer.LlmReview;
import interviewer.inw.assessment.QuestionReviewer.LlmReviews;
import interviewer.inw.assessment.QuestionReviewerTest.FakeLlm;
import interviewer.inw.grading.CodeRunner;
import interviewer.inw.llm.LlmClient;
import interviewer.inw.llm.LlmException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The whole generation with a fake model: two writing calls, the review and the rewrites in between. */
class AssessmentGeneratorFlowTest {

    /** Questions the fake reviewer flags as ambiguous, by question text ("S1?", "C2?", "K1?", ...). */
    private final Set<String> flagged = new HashSet<>();
    /** What the first multiple-choice call returns; tests may break questions in it. */
    private final List<LlmStoryQuestion> stories = new ArrayList<>(IntStream.rangeClosed(1, 3)
            .mapToObj(i -> story("S" + i, "correct S" + i)).toList());
    private final List<LlmCodeQuestion> code = new ArrayList<>(IntStream.rangeClosed(1, 3)
            .mapToObj(i -> code("C" + i, "correct C" + i)).toList());
    private final List<LlmConceptQuestion> concepts = new ArrayList<>(IntStream.rangeClosed(1, 4)
            .mapToObj(i -> concept("K" + i, "correct K" + i)).toList());
    /** How the fake writes a rewritten question; tests may make it break the rules. */
    private Function<String, String[]> rewrittenAnswers = id -> new String[] {"correct " + id, "x", "y", "z"};
    private boolean reviewFails;
    private boolean rewriteFails;

    private int writeCalls;
    private final FakeLlm llm = new FakeLlm(this::answer);

    @Test
    void theMultipleChoiceAndCodingQuestionsAreWrittenInSeparateFocusedCalls() {
        GeneratedAssessment assessment = generator(true).generate(Seniority.JUNIOR);

        assertThat(llm.prompts).extracting(LlmClient.Prompt::schemaName)
                .containsExactly("multiple_choice", "review", "coding");
        String multipleChoice = llm.prompts.get(0).user();
        assertThat(multipleChoice).contains("storyQuestions: exactly 3", "codeQuestions: exactly 3",
                "conceptQuestions: exactly 4", "mistake", "answerFormat")
                .doesNotContain("LeetCode").doesNotContain("Judge").doesNotContain("- Coding:");
        String coding = llm.prompts.get(2).user();
        assertThat(coding).contains("codingQuestions: exactly 2", "Judge.print", "- Coding:")
                .doesNotContain("storyQuestions").doesNotContain("Storytelling");
        assertThat(assessment.multipleChoiceQuestions()).extracting(MultipleChoiceQuestion::question)
                .containsExactly("C1?", "S1?", "K1?", "S2?", "C2?", "S3?", "K2?", "C3?", "K3?", "K4?");
        assertThat(assessment.codingQuestions()).hasSize(2);
    }

    @Test
    void questionsTheReviewFlagsAreRewrittenInTheirPlace() {
        flagged.addAll(List.of("S2?", "K1?"));

        GeneratedAssessment assessment = generator(true).generate(Seniority.MID);

        assertThat(llm.prompts).extracting(LlmClient.Prompt::schemaName)
                .containsExactly("multiple_choice", "review", "multiple_choice", "coding");
        LlmClient.Prompt rewrite = llm.prompts.get(2);
        assertThat(groupSizes(rewrite)).containsExactly(Map.entry("storyQuestions", 1),
                Map.entry("conceptQuestions", 1));
        assertThat(rewrite.user()).contains("storyQuestions 1 (earlier version: \"S2?\"): more than one answer "
                + "can be defended as correct").contains("conceptQuestions 1 (earlier version: \"K1?\")");
        assertThat(assessment.multipleChoiceQuestions()).extracting(MultipleChoiceQuestion::question)
                .containsExactly("C1?", "S1?", "new-conceptQuestions-1?", "new-storyQuestions-1?", "C2?", "S3?",
                        "K2?", "C3?", "K3?", "K4?");
    }

    @Test
    void aQuestionThatBreaksARuleIsRewrittenEvenWithoutTheReview() {
        concepts.set(1, concept("K2", "correct K2", "All of the above"));

        GeneratedAssessment assessment = generator(false).generate(Seniority.SENIOR);

        assertThat(llm.prompts).extracting(LlmClient.Prompt::schemaName)
                .containsExactly("multiple_choice", "multiple_choice", "coding");
        assertThat(llm.prompts.get(1).user()).contains("catch-all");
        assertThat(assessment.multipleChoiceQuestions()).extracting(MultipleChoiceQuestion::question)
                .contains("new-conceptQuestions-1?").doesNotContain("K2?");
    }

    @Test
    void aRewriteThatBreaksTheRulesKeepsAFlaggedQuestionButFailsABrokenOne() {
        flagged.add("S1?");
        rewrittenAnswers = id -> new String[] {"same", "same", "y", "z"};

        GeneratedAssessment assessment = generator(true).generate(Seniority.MID);
        assertThat(assessment.multipleChoiceQuestions()).extracting(MultipleChoiceQuestion::question)
                .contains("S1?");

        flagged.clear();
        code.set(0, code("C1", "correct C1", "correct C1"));
        assertThatThrownBy(() -> generator(true).generate(Seniority.MID))
                .isInstanceOf(AssessmentGenerationException.class);
    }

    @Test
    void aQuestionThatAsksWhatIsWrongAgainstItsKindIsRewrittenButNeverFailsTheAssessment() {
        code.set(1, new LlmCodeQuestion("Java Language", "trace a value", "int x = 1;\nSystem.out.println(x);",
                "What is wrong with C2?", "a value", "Because.", "correct C2", wrong("C2", "correct C2")));

        GeneratedAssessment assessment = generator(false).generate(Seniority.MID);
        assertThat(llm.prompts).extracting(LlmClient.Prompt::schemaName)
                .containsExactly("multiple_choice", "multiple_choice", "coding");
        assertThat(llm.prompts.get(1).user()).contains("codeQuestions 1 (earlier version: \"What is wrong with C2?\"): "
                + "it asks what is wrong, but it is a \"trace a value\" question");
        assertThat(assessment.multipleChoiceQuestions()).extracting(MultipleChoiceQuestion::question)
                .contains("new-codeQuestions-1?").doesNotContain("What is wrong with C2?");

        rewriteFails = true;
        assertThat(generator(false).generate(Seniority.MID).multipleChoiceQuestions())
                .extracting(MultipleChoiceQuestion::question).contains("What is wrong with C2?");
    }

    @Test
    void aQuestionWhoseWrongAnswersAreAboutSomethingElseIsRewritten() {
        concepts.set(2, new LlmConceptQuestion("Collections", "core fact",
                "Which Map implementation keeps its keys in insertion order?", "a Map implementation", "Because.",
                "LinkedHashMap keeps insertion order", List.of(
                        new LlmWrongAnswer("m", "Add a database index"),
                        new LlmWrongAnswer("m", "Increase the heap size"),
                        new LlmWrongAnswer("m", "TreeMap sorts the keys"))));

        GeneratedAssessment assessment = generator(false).generate(Seniority.MID);

        assertThat(llm.prompts.get(1).user()).contains("conceptQuestions 1 (earlier version: \"Which Map "
                + "implementation keeps its keys in insertion order?\"): these wrong answers are about something "
                + "other than the question", "\"Add a database index\", \"Increase the heap size\"");
        assertThat(assessment.multipleChoiceQuestions()).extracting(MultipleChoiceQuestion::question)
                .contains("new-conceptQuestions-1?");
    }

    @Test
    void realCompanyNamesTheModelStillWritesAreReplacedEverywhere() {
        stories.set(0, new LlmStoryQuestion("Concurrency", "next step",
                new LlmStory("You work at Spotify.", "Spotify's playlist sync broke.", "Details."),
                "class SpotifySync {}", "What should you check first at Spotify?", "an action", "Because.",
                "correct S1", wrong("S1", "correct S1")));

        GeneratedAssessment assessment = generator(false).generate(Seniority.MID);

        MultipleChoiceQuestion story = assessment.multipleChoiceQuestions().get(1);
        String invented = RealNames.replace("Spotify");
        assertThat(story.question()).isEqualTo("What should you check first at " + invented + "?");
        assertThat(story.scenario()).contains("You work at " + invented + ".").doesNotContain("Spotify");
        assertThat(story.code()).isEqualTo("class " + invented + "Sync {}");
        assertThat(story.options().get(story.correctOptionIndex())).isEqualTo("correct S1");
    }

    @Test
    void atMostFourQuestionsAreRewritten() {
        flagged.addAll(List.of("S1?", "S2?", "S3?", "C1?", "C2?", "C3?", "K1?", "K2?", "K3?", "K4?"));

        generator(true).generate(Seniority.MID);

        assertThat(groupSizes(llm.prompts.get(2))).containsExactly(Map.entry("storyQuestions", 3),
                Map.entry("codeQuestions", 1));
    }

    @Test
    void aFailedReviewOrRewriteKeepsTheQuestions() {
        reviewFails = true;
        GeneratedAssessment unreviewed = generator(true).generate(Seniority.MID);
        assertThat(llm.prompts).extracting(LlmClient.Prompt::schemaName)
                .containsExactly("multiple_choice", "review", "coding");
        assertThat(unreviewed.multipleChoiceQuestions()).hasSize(10);

        reviewFails = false;
        rewriteFails = true;
        flagged.add("C2?");
        GeneratedAssessment kept = generator(true).generate(Seniority.MID);
        assertThat(kept.multipleChoiceQuestions()).extracting(MultipleChoiceQuestion::question)
                .contains("C2?");
    }

    private AssessmentGenerator generator(boolean review) {
        llm.prompts.clear();
        writeCalls = 0;
        return new AssessmentGenerator(llm, new CodeRunner(), review);
    }

    private Object answer(LlmClient.Prompt prompt) {
        switch (prompt.schemaName()) {
            case "multiple_choice" -> {
                if (writeCalls++ == 0) {
                    return new LlmMultipleChoiceSet(List.copyOf(stories), List.copyOf(code), List.copyOf(concepts));
                }
                if (rewriteFails) {
                    throw new LlmException("down");
                }
                Map<String, Integer> sizes = groupSizes(prompt);
                return new LlmMultipleChoiceSet(
                        rewritten(sizes, "storyQuestions", id -> story(id, rewrittenAnswers.apply(id))),
                        rewritten(sizes, "codeQuestions", id -> code(id, rewrittenAnswers.apply(id))),
                        rewritten(sizes, "conceptQuestions", id -> concept(id, rewrittenAnswers.apply(id))));
            }
            case "review" -> {
                if (reviewFails) {
                    throw new LlmException("down");
                }
                List<LlmReview> reviews = new ArrayList<>();
                String text = prompt.user();
                for (int n = 1; text.contains("\nQuestion " + n + "\n"); n++) {
                    String block = text.substring(text.indexOf("\nQuestion " + n + "\n"));
                    String question = block.lines().filter(l -> l.startsWith("Question: ")).findFirst().orElseThrow()
                            .substring("Question: ".length());
                    String id = question.substring(0, question.length() - 1);
                    reviews.add(new LlmReview("r", QuestionReviewerTest.letterOf(text, n, "correct " + id),
                            List.of(), false, flagged.contains(question)));
                }
                return new LlmReviews(reviews);
            }
            case "coding" -> {
                // No reference solution, so nothing is compiled or run.
                LlmCodingQuestion q = new LlmCodingQuestion("Sum", "Return a + b.", List.of("a", "b"),
                        List.of(new LlmExample("1\n2", "3")), "small", "class Solution {}", null, null, List.of());
                return new LlmCodingSet(List.of(q, q));
            }
            default -> throw new AssertionError(prompt.schemaName());
        }
    }

    private static <T> List<T> rewritten(Map<String, Integer> sizes, String group, Function<String, T> question) {
        if (!sizes.containsKey(group)) {
            return null;
        }
        return IntStream.rangeClosed(1, sizes.get(group))
                .mapToObj(i -> question.apply("new-" + group + "-" + i)).toList();
    }

    /** The groups the schema of a multiple-choice call asks for, with their sizes, in order. */
    @SuppressWarnings("unchecked")
    private static Map<String, Integer> groupSizes(LlmClient.Prompt prompt) {
        Map<String, Object> properties = (Map<String, Object>) prompt.schema().get("properties");
        Map<String, Integer> sizes = new LinkedHashMap<>();
        properties.forEach((name, array) -> sizes.put(name, (Integer) ((Map<String, Object>) array).get("minItems")));
        return sizes;
    }

    private static LlmStoryQuestion story(String id, String... answers) {
        return new LlmStoryQuestion("Concurrency", "next step", new LlmStory("Setting.", "Situation.", "Details."), "", id + "?",
                "a cause", "Because.", answers[0], wrong(id, answers));
    }

    private static LlmCodeQuestion code(String id, String... answers) {
        return new LlmCodeQuestion("Java Language", "predict the output", "int x = 1;\nSystem.out.println(x);",
                id + "?", "the printed output", "Because.", answers[0], wrong(id, answers));
    }

    private static LlmConceptQuestion concept(String id, String... answers) {
        return new LlmConceptQuestion("Collections", "concept check", id + "?", "a statement", "Because.",
                answers[0], wrong(id, answers));
    }

    /** answers[1..3] are the wrong answers; missing ones are filled in from the id. */
    private static List<LlmWrongAnswer> wrong(String id, String... answers) {
        List<LlmWrongAnswer> wrong = new ArrayList<>();
        for (int i = 1; i <= 3; i++) {
            String answer = i < answers.length ? answers[i] : "wrong " + i + " " + id;
            wrong.add(new LlmWrongAnswer("thinks " + answer, answer));
        }
        return wrong;
    }
}
