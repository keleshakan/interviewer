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
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** {@link AssessmentGenerator#generateBatch}: one group, the same checks, no rewrite, a fake model. */
class AssessmentGeneratorBatchTest {

    /** Questions the fake reviewer flags as ambiguous, by question text. */
    private final Set<String> flagged = new HashSet<>();
    /** The key of questions whose key is not "correct <id>", for the fake reviewer. */
    private final Map<String, String> keys = new HashMap<>();
    private final List<LlmStoryQuestion> stories = new ArrayList<>(IntStream.rangeClosed(1, 3)
            .mapToObj(i -> story("S" + i)).toList());
    private final List<LlmCodeQuestion> code = new ArrayList<>(IntStream.rangeClosed(1, 3)
            .mapToObj(i -> plainCode("C" + i)).toList());
    private final List<LlmConceptQuestion> concepts = new ArrayList<>(IntStream.rangeClosed(1, 4)
            .mapToObj(i -> concept("K" + i)).toList());
    private List<LlmCodingQuestion> coding = List.of();
    private boolean reviewFails;
    private Runnable onWrite;

    private final FakeLlm llm = new FakeLlm(this::answer);

    @Test
    void aStoryBatchOfCleanQuestionsCostsTwoCallsAndKeepsAll() {
        QuestionPlan plan = QuestionPlan.random(Seniority.MID, new Random(7));
        List<GenerationStage> stages = new ArrayList<>();

        GeneratedBatch batch = generator(true).generateBatch(Seniority.MID, GeneratedBatch.Kind.STORY, plan,
                stages::add);

        assertThat(schemaNames()).containsExactly("multiple_choice_stories", "review");
        assertThat(stages).containsExactly(GenerationStage.WRITING_QUESTIONS, GenerationStage.CHECKING_QUESTIONS,
                GenerationStage.REVIEWING);
        assertThat(batch.level()).isEqualTo(Seniority.MID);
        assertThat(batch.kind()).isEqualTo(GeneratedBatch.Kind.STORY);
        assertThat(batch.written()).isEqualTo(3);
        assertThat(batch.reviewFailed()).isFalse();
        assertThat(batch.coding()).isEmpty();
        assertThat(batch.mc()).extracting(GeneratedBatch.CheckedQuestion::question).containsExactly("S1?", "S2?", "S3?");
        GeneratedBatch.CheckedQuestion first = batch.mc().getFirst();
        assertThat(first.group()).isEqualTo("story");
        assertThat(first.kind()).isEqualTo(plan.storyQuestions().getFirst().kind().name());
        assertThat(first.asksWhatIsWrong()).isEqualTo(plan.storyQuestions().getFirst().kind().asksWhatIsWrong());
        assertThat(first.topic()).isEqualTo(plan.storyQuestions().getFirst().topic());
        assertThat(first.scenario()).contains("Setting.");
        assertThat(first.correctAnswer()).isEqualTo("correct S1");
        assertThat(first.wrongAnswers()).hasSize(3).doesNotContain("correct S1");
        assertThat(first.verifiedByRun()).isFalse();
    }

    @Test
    void aFlaggedQuestionIsDroppedWithoutARewriteCall() {
        flagged.add("S2?");

        GeneratedBatch batch = generator(true).generateBatch(Seniority.JUNIOR, GeneratedBatch.Kind.STORY,
                QuestionPlan.random(Seniority.JUNIOR, new Random(3)), GenerationProgress.NONE);

        assertThat(schemaNames()).containsExactly("multiple_choice_stories", "review");
        assertThat(batch.written()).isEqualTo(3);
        assertThat(batch.mc()).extracting(GeneratedBatch.CheckedQuestion::question).containsExactly("S1?", "S3?");
        assertThat(batch.reviewFailed()).isFalse();
    }

    @Test
    void aQuestionThatBreaksARuleIsDropped() {
        concepts.set(1, new LlmConceptQuestion("Collections", "concept check", "K2?", "a statement", "Because.",
                "correct K2", List.of(new LlmWrongAnswer("m", "All of the above"), new LlmWrongAnswer("m", "x"),
                new LlmWrongAnswer("m", "y"))));

        GeneratedBatch batch = generator(true).generateBatch(Seniority.MID, GeneratedBatch.Kind.CONCEPT,
                QuestionPlan.random(Seniority.MID, new Random(2)), GenerationProgress.NONE);

        assertThat(schemaNames()).containsExactly("multiple_choice_concepts", "review");
        assertThat(batch.written()).isEqualTo(4);
        assertThat(batch.mc()).extracting(GeneratedBatch.CheckedQuestion::question)
                .containsExactly("K1?", "K3?", "K4?");
    }

    @Test
    void aFailedReviewKeepsNothingAndSaysSo() {
        reviewFails = true;

        GeneratedBatch batch = generator(true).generateBatch(Seniority.MID, GeneratedBatch.Kind.CONCEPT,
                QuestionPlan.random(Seniority.MID, new Random(2)), GenerationProgress.NONE);

        assertThat(batch.mc()).isEmpty();
        assertThat(batch.reviewFailed()).isTrue();
        assertThat(batch.written()).isEqualTo(4);
        assertThat(schemaNames()).containsExactly("multiple_choice_concepts", "review");
    }

    @Test
    void withTheReviewSwitchedOffTheBatchRefusesBeforeAnyCall() {
        AssessmentGenerator generator = generator(false);

        assertThat(generator.isReviewEnabled()).isFalse();
        assertThatThrownBy(() -> generator.generateBatch(Seniority.MID, GeneratedBatch.Kind.CODE,
                GenerationProgress.NONE)).isInstanceOf(IllegalStateException.class);
        assertThat(schemaNames()).isEmpty();
        assertThat(generator(true).isReviewEnabled()).isTrue();
    }

    @Test
    void aCodeBatchDropsAWrongKeyAndMarksTheRunVerifiedOnes() {
        code.set(0, snippet("C1", "System.out.println(1 + 2);", "4", "3", "12", "5"));
        // C2 keeps its plain snippet, which a run cannot confirm: kept, but not marked as verified.
        code.set(2, snippet("C3", "System.out.println(\"a\" + 1 + 2);", "a12", "a3", "3a", "12a"));

        GeneratedBatch batch = generator(true).generateBatch(Seniority.MID, GeneratedBatch.Kind.CODE,
                runnablePlan(Seniority.MID), GenerationProgress.NONE);

        // The wrong key is dropped, not rewritten and not swapped.
        assertThat(schemaNames()).containsExactly("multiple_choice_code", "review");
        assertThat(batch.mc()).extracting(GeneratedBatch.CheckedQuestion::question).containsExactly("C2?", "C3?");
        assertThat(batch.mc()).allSatisfy(q -> {
            assertThat(q.group()).isEqualTo("code");
            assertThat(q.code()).isNotBlank();
        });
        assertThat(batch.mc().get(0).verifiedByRun()).isFalse();
        assertThat(batch.mc().get(1).verifiedByRun()).isTrue();
        assertThat(batch.mc().get(1).correctAnswer()).isEqualTo("a12");
    }

    @Test
    void aCodingBatchKeepsOnlyQuestionsWithTestsInOneCall() {
        QuestionPlan plan = QuestionPlan.random(Seniority.MID, new Random(5));
        coding = List.of(codingQuestion("Sum", "class Solution {}"), codingQuestion("Product", null));
        List<GenerationStage> stages = new ArrayList<>();
        AssessmentGenerator generator = new AssessmentGenerator(llm, new CountingRunner(), true);

        GeneratedBatch batch = generator.generateBatch(Seniority.MID, GeneratedBatch.Kind.CODING, plan, stages::add);

        assertThat(schemaNames()).containsExactly("coding");
        assertThat(stages).containsExactly(GenerationStage.WRITING_CODING, GenerationStage.TESTING_CODING);
        assertThat(batch.written()).isEqualTo(2);
        assertThat(batch.mc()).isEmpty();
        assertThat(batch.coding()).hasSize(1);
        GeneratedBatch.CheckedCoding kept = batch.coding().getFirst();
        assertThat(kept.pattern()).isEqualTo(plan.codingQuestions().getFirst().pattern().name());
        assertThat(kept.question().title()).isEqualTo("Sum");
        assertThat(kept.question().testCases().size()).isGreaterThanOrEqualTo(AssessmentGenerator.MIN_TESTS);
    }

    @Test
    void aCancelFromTheProgressCallbackIsNotSwallowed() {
        GenerationProgress cancelAtReview = stage -> {
            if (stage == GenerationStage.REVIEWING) {
                throw new GenerationCancelledException();
            }
        };

        assertThatThrownBy(() -> generator(true).generateBatch(Seniority.MID, GeneratedBatch.Kind.STORY,
                QuestionPlan.random(Seniority.MID, new Random(1)), cancelAtReview))
                .isInstanceOf(GenerationCancelledException.class);
        assertThat(schemaNames()).containsExactly("multiple_choice_stories");
    }

    @Test
    void anInterruptedModelCallEndsAsACancel() {
        onWrite = () -> {
            Thread.currentThread().interrupt();
            throw new LlmException("The request to the model was interrupted.");
        };
        try {
            assertThatThrownBy(() -> generator(true).generateBatch(Seniority.MID, GeneratedBatch.Kind.STORY,
                    GenerationProgress.NONE)).isInstanceOf(GenerationCancelledException.class);
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void aFailedWriteIsAnOrdinaryFailure() {
        onWrite = () -> {
            throw new LlmException("down");
        };

        assertThatThrownBy(() -> generator(true).generateBatch(Seniority.MID, GeneratedBatch.Kind.STORY,
                GenerationProgress.NONE)).isInstanceOf(LlmException.class).hasMessage("down");
    }

    @Test
    void theGroupsOfARandomPlanFitTheirSizes() {
        assertThat(generator(true).generateBatch(Seniority.SENIOR, GeneratedBatch.Kind.CONCEPT,
                GenerationProgress.NONE).mc()).hasSize(4);
    }

    private AssessmentGenerator generator(boolean review) {
        llm.prompts.clear();
        return new AssessmentGenerator(llm, new CodeRunner(), review);
    }

    private List<String> schemaNames() {
        return llm.prompts.stream().map(LlmClient.Prompt::schemaName).toList();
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

    private Object answer(LlmClient.Prompt prompt) {
        switch (prompt.schemaName()) {
            case "multiple_choice_stories" -> {
                write();
                return new LlmMultipleChoiceSet(List.copyOf(stories), null, null);
            }
            case "multiple_choice_code" -> {
                write();
                return new LlmMultipleChoiceSet(null, List.copyOf(code), null);
            }
            case "multiple_choice_concepts" -> {
                write();
                return new LlmMultipleChoiceSet(null, null, List.copyOf(concepts));
            }
            case "coding" -> {
                write();
                return new LlmCodingSet(coding);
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
                    reviews.add(new LlmReview("r", QuestionReviewerTest.letterOf(text, n,
                            keys.getOrDefault(id, "correct " + id)), List.of(), false, flagged.contains(question)));
                }
                return new LlmReviews(reviews);
            }
            default -> throw new AssertionError(prompt.schemaName());
        }
    }

    private void write() {
        if (onWrite != null) {
            onWrite.run();
        }
    }

    private LlmCodeQuestion snippet(String id, String snippet, String... answers) {
        keys.put(id, answers[0]);
        return new LlmCodeQuestion("Java Language", "predict the output", snippet, id + "?", "the printed output",
                "Because.", answers[0], wrong(id, answers));
    }

    private static LlmCodingQuestion codingQuestion(String title, String reference) {
        return new LlmCodingQuestion(title, "Return a + b.", List.of("a", "b"),
                List.of(new LlmExample("1\n2", "3")), "small", "class Solution {}", reference,
                reference == null ? null : "public class Main {}", List.of("3\n4", "5\n6", "7\n8"));
    }

    /** Runs nothing: each input's output is its position, so the outputs are all different. */
    private static final class CountingRunner extends CodeRunner {

        @Override
        public boolean isAvailable() {
            return true;
        }

        @Override
        public Execution execute(String source, List<String> inputs) {
            return new Execution(null, IntStream.range(0, inputs.size())
                    .mapToObj(i -> new RunResult(Status.OK, "out" + i, ""))
                    .toList());
        }
    }

    private static LlmStoryQuestion story(String id) {
        return new LlmStoryQuestion("Concurrency", "next step", new LlmStory("Setting.", "Situation.", "Details."), "",
                id + "?", "a cause", "Because.", "correct " + id, wrong(id, "correct " + id));
    }

    private static LlmCodeQuestion plainCode(String id) {
        return new LlmCodeQuestion("Java Language", "predict the output", "int x = 1;\nSystem.out.println(x);",
                id + "?", "the printed output", "Because.", "correct " + id, wrong(id, "correct " + id));
    }

    private static LlmConceptQuestion concept(String id) {
        return new LlmConceptQuestion("Collections", "concept check", id + "?", "a statement", "Because.",
                "correct " + id, wrong(id, "correct " + id));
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
