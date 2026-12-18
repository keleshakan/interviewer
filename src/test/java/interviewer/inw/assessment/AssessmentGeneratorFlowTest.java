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
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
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
    /** Runs when the fake receives the rewrite or review call, before it answers. */
    private Runnable onRewrite;
    private Runnable onReview;
    /** The key of questions whose key is not "correct <id>", for the fake reviewer. */
    private final Map<String, String> correctAnswers = new HashMap<>();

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
    void aFieldFarOverTheLengthLimitIsRewrittenLikeAnyBrokenQuestion() {
        concepts.set(1, concept("K2", "x".repeat(AssessmentSchema.MAX_SHORT * 2), "a", "b", "c"));

        GeneratedAssessment assessment = generator(false).generate(Seniority.SENIOR);

        assertThat(llm.prompts.get(1).user()).contains("far too long");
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

    @Test
    void correctSnippetsCostNoExtraModelCall() {
        code.set(0, snippetQuestion("C1", "System.out.println(1 + 2);", "3", "12", "4", "5"));

        GeneratedAssessment assessment = generator(true).generate(Seniority.MID, runnablePlan(Seniority.MID));

        assertThat(llm.prompts).extracting(LlmClient.Prompt::schemaName)
                .containsExactly("multiple_choice", "review", "coding");
        MultipleChoiceQuestion c1 = assessment.multipleChoiceQuestions().getFirst();
        assertThat(c1.options().get(c1.correctOptionIndex())).isEqualTo("3");
    }

    @Test
    void aCodeQuestionWithAWrongKeyIsRewrittenFirstAndTheCorrectedVersionIsUsed() {
        code.set(0, snippetQuestion("C1", "System.out.println(1 + 2);", "4", "3", "12", "5"));
        flagged.addAll(List.of("S1?", "S2?", "S3?", "K1?"));
        // The rewritten snippet prints 1, and so does its key.
        rewrittenAnswers = id -> new String[] {"1", "2", "3", "4"};

        GeneratedAssessment assessment = generator(true).generate(Seniority.MID, runnablePlan(Seniority.MID));

        LlmClient.Prompt rewrite = llm.prompts.get(2);
        // Rule problems and mismatches come before review flags, so the code question is among the 4 rewrites.
        assertThat(groupSizes(rewrite)).containsEntry("codeQuestions", 1);
        assertThat(rewrite.user()).contains("codeQuestions 1 (earlier version: \"C1?\"): the correct answer is "
                + "wrong: running this code prints \"3\"");
        MultipleChoiceQuestion c1 = assessment.multipleChoiceQuestions().getFirst();
        assertThat(c1.question()).isEqualTo("new-codeQuestions-1?");
        assertThat(c1.options().get(c1.correctOptionIndex())).isEqualTo("1");
    }

    @Test
    void aKeyThatStaysWrongIsSwappedForTheAnswerTheRunProves() {
        code.set(0, snippetQuestion("C1", "System.out.println(1 + 2);", "4", "3", "12", "5"));
        // The rewrite is wrong again (it prints 1, its key says 2), so it is not used.
        rewrittenAnswers = id -> new String[] {"2", "1", "3", "4"};

        GeneratedAssessment assessment = generator(false).generate(Seniority.MID, runnablePlan(Seniority.MID));

        assertThat(llm.prompts).extracting(LlmClient.Prompt::schemaName)
                .containsExactly("multiple_choice", "multiple_choice", "coding");
        MultipleChoiceQuestion c1 = assessment.multipleChoiceQuestions().getFirst();
        assertThat(c1.question()).isEqualTo("C1?");
        assertThat(c1.options()).containsExactlyInAnyOrder("3", "4", "12", "5");
        assertThat(c1.options().get(c1.correctOptionIndex())).isEqualTo("3");
        assertThat(c1.explanation()).isEqualTo("Running this code prints: 3.");
    }

    @Test
    void aKeyThatStaysWrongWithoutAMatchingWrongAnswerFailsTheAssessment() {
        code.set(0, snippetQuestion("C1", "int a = 0;\nSystem.out.println(10 / a);", "0", "10", "Infinity", "NaN"));
        rewrittenAnswers = id -> new String[] {"2", "1", "3", "4"};

        assertThatThrownBy(() -> generator(false).generate(Seniority.MID, runnablePlan(Seniority.MID)))
                .isInstanceOf(AssessmentGenerationException.class)
                .hasMessage("The model returned a question with a wrong answer. Please try again.");
        assertThat(llm.prompts.get(1).user())
                .contains("the correct answer is wrong: this code throws ArithmeticException");
    }

    @Test
    void theSnippetCheckRunsWithoutTheReview() {
        code.set(2, snippetQuestion("C3", "System.out.println(\"a\" + 1 + 2);", "a3", "a12", "3a", "12a"));
        rewrittenAnswers = id -> new String[] {"1", "2", "3", "4"};

        GeneratedAssessment assessment = generator(false).generate(Seniority.SENIOR, runnablePlan(Seniority.SENIOR));

        assertThat(llm.prompts).extracting(LlmClient.Prompt::schemaName)
                .containsExactly("multiple_choice", "multiple_choice", "coding");
        assertThat(llm.prompts.get(1).user()).contains("codeQuestions 1 (earlier version: \"C3?\"): the correct "
                + "answer is wrong: running this code prints \"a12\"");
        assertThat(assessment.multipleChoiceQuestions()).extracting(MultipleChoiceQuestion::question)
                .contains("new-codeQuestions-1?").doesNotContain("C3?");
    }

    @Test
    void everyStageIsReportedInOrder() {
        flagged.add("S2?");
        List<GenerationStage> stages = new ArrayList<>();

        generator(true).generate(Seniority.MID, stages::add);

        assertThat(stages).containsExactly(GenerationStage.values());
    }

    @Test
    void stagesThatDoNotRunAreNotReported() {
        List<GenerationStage> stages = new ArrayList<>();

        generator(false).generate(Seniority.MID, stages::add);

        assertThat(stages).containsExactly(GenerationStage.WRITING_QUESTIONS, GenerationStage.CHECKING_QUESTIONS,
                GenerationStage.WRITING_CODING, GenerationStage.TESTING_CODING);
    }

    @Test
    void aCancelStopsTheGenerationAtTheNextStage() {
        flagged.add("S2?");
        GenerationProgress cancelAtRewrite = stage -> {
            if (stage == GenerationStage.REWRITING) {
                throw new GenerationCancelledException();
            }
        };

        assertThatThrownBy(() -> generator(true).generate(Seniority.MID, cancelAtRewrite))
                .isInstanceOf(GenerationCancelledException.class);
        assertThat(llm.prompts).extracting(LlmClient.Prompt::schemaName).containsExactly("multiple_choice", "review");
    }

    @Test
    void aCancelDuringTheRewriteOrReviewIsNotSwallowed() {
        flagged.add("S2?");
        onRewrite = () -> {
            throw new GenerationCancelledException();
        };
        assertThatThrownBy(() -> generator(true).generate(Seniority.MID))
                .isInstanceOf(GenerationCancelledException.class);

        // A cancel interrupts the thread; the model call then fails like any other call.
        onRewrite = () -> {
            Thread.currentThread().interrupt();
            throw new LlmException("The request to the model was interrupted.");
        };
        try {
            assertThatThrownBy(() -> generator(true).generate(Seniority.MID))
                    .isInstanceOf(GenerationCancelledException.class);
        } finally {
            Thread.interrupted();
        }

        onRewrite = null;
        onReview = () -> {
            Thread.currentThread().interrupt();
            throw new LlmException("The request to the model was interrupted.");
        };
        try {
            assertThatThrownBy(() -> generator(true).generate(Seniority.MID))
                    .isInstanceOf(GenerationCancelledException.class);
            assertThat(llm.prompts).extracting(LlmClient.Prompt::schemaName)
                    .containsExactly("multiple_choice", "review");
        } finally {
            Thread.interrupted();
        }
    }

    /** A random plan whose three code questions are of the kinds the snippet check runs. */
    private static QuestionPlan runnablePlan(Seniority level) {
        QuestionPlan plan = QuestionPlan.random(level, new Random(1));
        List<String> kinds = List.of("predict the output", "trace a value", "compile or run outcome");
        List<QuestionPlan.CodeQuestion> codeQuestions = IntStream.range(0, 3)
                .mapToObj(i -> new QuestionPlan.CodeQuestion(plan.codeQuestions().get(i).topic(),
                        QuestionKinds.byName(kinds.get(i)), plan.codeQuestions().get(i).theme()))
                .toList();
        return new QuestionPlan(plan.storyQuestions(), codeQuestions, plan.conceptQuestions(),
                plan.codingQuestions());
    }

    private LlmCodeQuestion snippetQuestion(String id, String snippet, String... answers) {
        correctAnswers.put(id, answers[0]);
        return new LlmCodeQuestion("Java Language", "predict the output", snippet, id + "?", "the printed output",
                "Because.", answers[0], wrong(id, answers));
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
                if (onRewrite != null) {
                    onRewrite.run();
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
                if (onReview != null) {
                    onReview.run();
                }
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
                    reviews.add(new LlmReview("r", QuestionReviewerTest.letterOf(text, n,
                            correctAnswers.getOrDefault(id, "correct " + id)),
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
