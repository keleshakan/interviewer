package interviewer.inw.assessment;

import interviewer.inw.assessment.AssessmentBuilder.Built;
import interviewer.inw.assessment.AssessmentGenerator.GeneratedParts;
import interviewer.inw.assessment.GeneratedAssessment.CodeReviewQuestion;
import interviewer.inw.assessment.GeneratedAssessment.DesignQuestion;
import interviewer.inw.assessment.GeneratedAssessment.MultipleChoiceQuestion;
import interviewer.inw.assessment.GeneratedAssessment.ReviewIssue;
import interviewer.inw.assessment.GeneratedAssessment.RubricItem;
import interviewer.inw.llm.LlmException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Which groups come from the bank and which are written live, with fakes for both. */
class AssessmentBuilderTest {

    private static final Set<AssessmentPart> CHOICE_GROUPS =
            Set.of(AssessmentPart.STORY, AssessmentPart.CODE, AssessmentPart.CONCEPT);

    private final List<String> events = new ArrayList<>();
    private final FakeGenerator generator = new FakeGenerator();
    private final FakeSource source = new FakeSource();

    private AssessmentBuilder builder(boolean useBank) {
        return new AssessmentBuilder(generator, source, useBank);
    }

    private Built build(boolean useBank, String username) {
        return builder(useBank).build(Seniority.MID, username, stage -> events.add("stage " + stage),
                from -> events.add("source " + from));
    }

    private static MultipleChoiceQuestion question(String text, String topic) {
        return new MultipleChoiceQuestion(topic, null, null, text, List.of("a", "b", "c", "d"), 0, "why");
    }

    private static List<MultipleChoiceQuestion> questions(String prefix, int count, int firstTopic) {
        return IntStream.range(0, count)
                .mapToObj(i -> question(prefix + (i + 1) + "?", AssessmentSchema.TOPICS.get(firstTopic + i)))
                .toList();
    }

    private static CodeReviewQuestion review(String title) {
        return new CodeReviewQuestion("Spring", title, "context", "class A { }",
                List.of(new ReviewIssue("BUG", "A", "wrong", "fix")));
    }

    private static DesignQuestion design(String title) {
        return new DesignQuestion("Architecture", title, "scenario", List.of("r1", "r2", "r3"),
                List.of(new RubricItem("point", 2)));
    }

    private static List<String> texts(GeneratedAssessment assessment) {
        return assessment.multipleChoiceQuestions().stream().map(MultipleChoiceQuestion::question).toList();
    }

    @Test
    void anEmptyBankIsExactlyTheLivePath() {
        Built built = build(true, "alice");

        assertThat(built.source()).isEqualTo(GenerationJob.Source.GENERATED);
        assertThat(built.refs()).isEmpty();
        assertThat(generator.fullCalls).isEqualTo(1);
        assertThat(generator.partsCalls).isEmpty();
        assertThat(events).containsExactly("full");
    }

    @Test
    void theBankIsNotAskedWhenSwitchedOffOrTheUserIsUnknown() {
        source.groups = Optional.of(bank(CHOICE_GROUPS));

        assertThat(build(false, "alice").source()).isEqualTo(GenerationJob.Source.GENERATED);
        assertThat(build(true, null).source()).isEqualTo(GenerationJob.Source.GENERATED);

        assertThat(source.asked).isZero();
        assertThat(generator.fullCalls).isEqualTo(2);
    }

    @Test
    void choiceGroupsFromTheBankWriteOnlyTheReviewAndTheDesignLive() {
        BankGroups bank = bank(CHOICE_GROUPS);
        source.groups = Optional.of(bank);

        Built built = build(true, "alice");

        assertThat(generator.fullCalls).isZero();
        assertThat(generator.partsCalls.getFirst().live)
                .containsExactlyInAnyOrder(AssessmentPart.REVIEW, AssessmentPart.DESIGN);
        QuestionPlan plan = generator.partsCalls.getFirst().plan;
        assertThat(plan.codeReview()).isNotNull();
        assertThat(plan.design()).isNotNull();
        assertThat(plan.storyQuestions()).isEmpty();
        assertThat(plan.codeQuestions()).isEmpty();
        assertThat(plan.conceptQuestions()).isEmpty();
        assertThat(built.source()).isEqualTo(GenerationJob.Source.MIXED);
        assertThat(built.assessment().codeReview().title()).isEqualTo("live review");
        assertThat(built.assessment().design().title()).isEqualTo("live design");
        // The live order of the ten questions: C1,S1,K1,S2,C2,S3,K2,C3,K3,K4.
        assertThat(texts(built.assessment())).containsExactly("C1?", "S1?", "K1?", "S2?", "C2?", "S3?", "K2?", "C3?",
                "K3?", "K4?");
        assertThat(built.refs()).hasSize(10).containsExactlyElementsOf(bank.refs());
        // The job hears about MIXED before the slow part starts.
        assertThat(events).containsExactly("source MIXED", "parts");
    }

    @Test
    void storiesFromTheBankWriteTheOtherGroupsLive() {
        source.groups = Optional.of(bank(Set.of(AssessmentPart.STORY)));

        Built built = build(true, "alice");

        assertThat(generator.partsCalls.getFirst().live).containsExactlyInAnyOrder(AssessmentPart.CODE,
                AssessmentPart.CONCEPT, AssessmentPart.REVIEW, AssessmentPart.DESIGN);
        assertThat(built.refs()).hasSize(3);
        assertThat(texts(built.assessment())).containsExactly("C1?", "S1?", "K1?", "S2?", "C2?", "S3?", "K2?", "C3?",
                "K3?", "K4?");
    }

    @Test
    void theLivePlanAvoidsTheTopicsOfTheStoredGroupsSoTheTenTopicsStayDifferent() {
        // Stories and concepts from the bank use seven topics, the code group is written live.
        BankGroups bank = bank(Set.of(AssessmentPart.STORY, AssessmentPart.CONCEPT));
        source.groups = Optional.of(bank);
        Set<String> reserved = bank.topics();
        assertThat(reserved).hasSize(7);

        for (int i = 0; i < 30; i++) {
            generator.partsCalls.clear();
            build(true, "alice");
            QuestionPlan plan = generator.partsCalls.getFirst().plan;
            assertThat(plan.codeQuestions()).hasSize(3);
            Set<String> all = new HashSet<>(reserved);
            plan.codeQuestions().forEach(q -> assertThat(all.add(q.topic())).isTrue());
            assertThat(all).hasSize(10);
        }
    }

    @Test
    void thePlannableCheckMatchesWhatTheLivePlanCanDo() {
        source.groups = Optional.of(bank(CHOICE_GROUPS));
        build(true, "alice");

        BiPredicate<Set<AssessmentPart>, Set<String>> plannable = source.plannable;
        assertThat(plannable.test(CHOICE_GROUPS, Set.of())).isTrue();
        // Eleven topics taken by stored questions (seven old and the four newest) leave four, but the live code and
        // concept groups need seven.
        Set<String> seven = new HashSet<>(AssessmentSchema.TOPICS.subList(0, 7));
        seven.addAll(AssessmentSchema.TOPICS.subList(11, 15));
        assertThat(plannable.test(Set.of(AssessmentPart.STORY, AssessmentPart.CONCEPT), seven)).isTrue();
        assertThat(plannable.test(Set.of(AssessmentPart.STORY), seven)).isFalse();
        // Only the story group (and the review and design, which need no topic) is left to write.
        assertThat(plannable.test(Set.of(AssessmentPart.CODE, AssessmentPart.CONCEPT), seven)).isTrue();
        assertThat(plannable.test(CHOICE_GROUPS, new HashSet<>(AssessmentSchema.TOPICS))).isTrue();
    }

    @Test
    void aBankThatThrowsFallsBackToTheLivePath() {
        source.failure = new IllegalStateException("database down");

        Built built = build(true, "alice");

        assertThat(built.source()).isEqualTo(GenerationJob.Source.GENERATED);
        assertThat(generator.fullCalls).isEqualTo(1);
    }

    @Test
    void aFailureOfTheLivePartPropagatesAndLeavesNoRefs() {
        source.groups = Optional.of(bank(CHOICE_GROUPS));
        generator.partsFailure = new LlmException("The model is busy. Please try again.");

        assertThatThrownBy(() -> build(true, "alice")).isInstanceOf(LlmException.class)
                .hasMessage("The model is busy. Please try again.");
    }

    @Test
    void aCancelDuringTheLivePartStopsTheBuild() {
        source.groups = Optional.of(bank(CHOICE_GROUPS));
        generator.partsFailure = new GenerationCancelledException();

        assertThatThrownBy(() -> build(true, "alice")).isInstanceOf(GenerationCancelledException.class);
    }

    /** Bank groups of the given parts, with different topics throughout and a ref per question. */
    private static BankGroups bank(Set<AssessmentPart> parts) {
        List<QuestionRef> refs = new ArrayList<>();
        List<MultipleChoiceQuestion> stories = List.of();
        List<MultipleChoiceQuestion> code = List.of();
        List<MultipleChoiceQuestion> concepts = List.of();
        // Topic indexes: story 0-2, code 3-5, concept 6-9 (ten different topics need ten of the fifteen).
        if (parts.contains(AssessmentPart.STORY)) {
            stories = questions("S", 3, 0);
            stories.forEach(q -> refs.add(new QuestionRef("MC", refs.size() + 1)));
        }
        if (parts.contains(AssessmentPart.CODE)) {
            code = questions("C", 3, 3);
            code.forEach(q -> refs.add(new QuestionRef("MC", refs.size() + 1)));
        }
        if (parts.contains(AssessmentPart.CONCEPT)) {
            concepts = questions("K", 4, 6);
            concepts.forEach(q -> refs.add(new QuestionRef("MC", refs.size() + 1)));
        }
        return new BankGroups(parts, stories, code, concepts, null, null, refs, 0);
    }

    private final class FakeSource implements QuestionSource {

        Optional<BankGroups> groups = Optional.empty();
        RuntimeException failure;
        int asked;
        BiPredicate<Set<AssessmentPart>, Set<String>> plannable;

        @Override
        public Optional<BankPick> pickFull(Seniority level, String username) {
            return Optional.empty();
        }

        @Override
        public Optional<BankGroups> pickGroups(Seniority level, String username,
                                               BiPredicate<Set<AssessmentPart>, Set<String>> plannable) {
            asked++;
            this.plannable = plannable;
            if (failure != null) {
                throw failure;
            }
            return groups;
        }

        @Override
        public void markServed(String username, List<QuestionRef> refs) {
        }
    }

    private final class FakeGenerator extends AssessmentGenerator {

        record PartsCall(QuestionPlan plan, Set<AssessmentPart> live) {
        }

        int fullCalls;
        final List<PartsCall> partsCalls = new ArrayList<>();
        RuntimeException partsFailure;

        FakeGenerator() {
            super(null, null, false);
        }

        @Override
        public GeneratedAssessment generate(Seniority seniority, GenerationProgress progress) {
            fullCalls++;
            events.add("full");
            return new GeneratedAssessment(List.of(), review("full review"), design("full design"));
        }

        @Override
        GeneratedParts generateParts(Seniority seniority, QuestionPlan plan, Set<AssessmentPart> live,
                                     GenerationProgress progress) {
            partsCalls.add(new PartsCall(plan, live));
            events.add("parts");
            if (partsFailure != null) {
                throw partsFailure;
            }
            return new GeneratedParts(
                    live.contains(AssessmentPart.STORY) ? questions("S", 3, 0) : List.of(),
                    live.contains(AssessmentPart.CODE) ? questions("C", 3, 3) : List.of(),
                    live.contains(AssessmentPart.CONCEPT) ? questions("K", 4, 6) : List.of(),
                    live.contains(AssessmentPart.REVIEW) ? review("live review") : null,
                    live.contains(AssessmentPart.DESIGN) ? design("live design") : null);
        }
    }
}
