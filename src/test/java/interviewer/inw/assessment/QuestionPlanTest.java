package interviewer.inw.assessment;

import interviewer.inw.assessment.CodeThemes.CodeTheme;
import interviewer.inw.assessment.QuestionPlan.CodeQuestion;
import interviewer.inw.assessment.QuestionPlan.ConceptQuestion;
import interviewer.inw.assessment.QuestionPlan.Story;
import interviewer.inw.assessment.QuestionPlan.StoryQuestion;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class QuestionPlanTest {

    @ParameterizedTest
    @EnumSource(Seniority.class)
    void everyQuestionGetsADifferentTopicAndEveryStoryADifferentSettingRoleAndOpening(Seniority level) {
        for (long seed = 0; seed < 50; seed++) {
            QuestionPlan plan = QuestionPlan.random(level, new Random(seed));

            assertThat(plan.storyQuestions()).hasSize(AssessmentSchema.STORY_QUESTIONS);
            assertThat(plan.codeQuestions()).hasSize(AssessmentSchema.CODE_QUESTIONS);
            assertThat(plan.conceptQuestions()).hasSize(AssessmentSchema.CONCEPT_QUESTIONS);

            List<String> topics = Stream.of(
                    plan.storyQuestions().stream().map(StoryQuestion::topic),
                    plan.codeQuestions().stream().map(CodeQuestion::topic),
                    plan.conceptQuestions().stream().map(ConceptQuestion::topic)).flatMap(s -> s).toList();
            assertThat(topics).hasSize(10).doesNotHaveDuplicates().isSubsetOf(AssessmentSchema.TOPICS);

            assertThat(plan.codeQuestions()).extracting(q -> q.kind().name())
                    .doesNotHaveDuplicates().isSubsetOf(AssessmentSchema.CODE_KINDS);
            assertThat(plan.conceptQuestions()).extracting(q -> q.kind().name())
                    .doesNotHaveDuplicates().isSubsetOf(AssessmentSchema.CONCEPT_KINDS);
            assertThat(plan.storyQuestions()).extracting(q -> q.kind().name())
                    .doesNotHaveDuplicates().isSubsetOf(AssessmentSchema.STORY_KINDS);

            List<Story> stories = plan.storyQuestions().stream().map(StoryQuestion::story).toList();
            assertThat(stories).extracting(Story::setting).doesNotHaveDuplicates();
            assertThat(stories).extracting(Story::role).doesNotHaveDuplicates();
            assertThat(stories).extracting(Story::opening).doesNotHaveDuplicates();
            assertThat(stories).extracting(Story::company).doesNotHaveDuplicates().isSubsetOf(RealNames.INVENTED);
        }
    }

    @ParameterizedTest
    @EnumSource(Seniority.class)
    void atMostOneCodeQuestionAndOneStoryAskWhatIsWrongAndEveryKindIsUsed(Seniority level) {
        Set<String> codeKinds = new HashSet<>();
        Set<String> storyKinds = new HashSet<>();
        int withoutBugQuestion = 0;
        for (long seed = 0; seed < 200; seed++) {
            QuestionPlan plan = QuestionPlan.random(level, new Random(seed));
            long codeWhatIsWrong = plan.codeQuestions().stream().filter(q -> q.kind().asksWhatIsWrong()).count();
            long storyWhatIsWrong = plan.storyQuestions().stream().filter(q -> q.kind().asksWhatIsWrong()).count();
            assertThat(codeWhatIsWrong).isLessThanOrEqualTo(1);
            assertThat(storyWhatIsWrong).isLessThanOrEqualTo(1);
            if (codeWhatIsWrong == 0) {
                withoutBugQuestion++;
            }
            plan.codeQuestions().forEach(q -> codeKinds.add(q.kind().name()));
            plan.storyQuestions().forEach(q -> storyKinds.add(q.kind().name()));
            assertThat(plan.storyQuestions()).allSatisfy(q -> assertThat(QuestionKinds.OPENINGS)
                    .contains(q.story().opening()));
        }
        assertThat(codeKinds).containsExactlyInAnyOrderElementsOf(AssessmentSchema.CODE_KINDS);
        assertThat(storyKinds).containsExactlyInAnyOrderElementsOf(AssessmentSchema.STORY_KINDS);
        assertThat(withoutBugQuestion).isGreaterThan(0);
    }

    @Test
    void storiesMostlyBeginTheWayTheirKindSuits() {
        int suiting = 0;
        int total = 0;
        for (long seed = 0; seed < 100; seed++) {
            for (StoryQuestion q : QuestionPlan.random(Seniority.MID, new Random(seed)).storyQuestions()) {
                total++;
                if (q.kind().openings().contains(q.story().opening())) {
                    suiting++;
                }
            }
        }
        assertThat(suiting).isGreaterThan(total * 8 / 10);
    }

    @Test
    void everyStoryKindHasOpeningsAndOnlyCodeAndStoryKindsMayAskWhatIsWrong() {
        assertThat(QuestionKinds.STORY).allSatisfy(kind -> assertThat(kind.openings()).isNotEmpty()
                .isSubsetOf(QuestionKinds.OPENINGS));
        assertThat(QuestionKinds.CODE.stream().filter(QuestionKinds.Kind::asksWhatIsWrong))
                .extracting(QuestionKinds.Kind::name).containsExactly("find the bug", "choose the fix");
        assertThat(QuestionKinds.STORY.stream().filter(QuestionKinds.Kind::asksWhatIsWrong))
                .extracting(QuestionKinds.Kind::name).containsExactly("find the cause");
        assertThat(QuestionKinds.CONCEPT).noneMatch(QuestionKinds.Kind::asksWhatIsWrong);
        assertThat(QuestionKinds.byName("trace a value")).isSameAs(QuestionKinds.CODE.get(1));
        assertThat(QuestionKinds.byName("unknown")).isNull();
    }

    @ParameterizedTest
    @EnumSource(Seniority.class)
    void codeQuestionsUseThemesOfTheirOwnLevel(Seniority level) {
        List<CodeTheme> themes = CodeThemes.forLevel(level);
        for (long seed = 0; seed < 50; seed++) {
            for (CodeQuestion q : QuestionPlan.random(level, new Random(seed)).codeQuestions()) {
                assertThat(themes).contains(new CodeTheme(q.topic(), q.theme()));
            }
        }
    }

    @ParameterizedTest
    @EnumSource(Seniority.class)
    void everyLevelHasEnoughThemesWithValidTopics(Seniority level) {
        List<CodeTheme> themes = CodeThemes.forLevel(level);

        assertThat(themes).extracting(CodeTheme::topic).isSubsetOf(AssessmentSchema.TOPICS);
        assertThat(themes.stream().map(CodeTheme::topic).distinct().count())
                .isGreaterThanOrEqualTo(AssessmentSchema.CODE_QUESTIONS);
    }

    @Test
    void theTwoCodingQuestionsHaveTheLevelsDifficultyAndDifferentVaryingPatterns() {
        for (Seniority level : Seniority.values()) {
            Set<String> patterns = new HashSet<>();
            for (int seed = 0; seed < 40; seed++) {
                List<QuestionPlan.CodingPlan> coding = QuestionPlan.random(level, new Random(seed)).codingQuestions();
                assertThat(coding).hasSize(AssessmentSchema.CODING_QUESTIONS);
                assertThat(coding).extracting(QuestionPlan.CodingPlan::pattern).doesNotHaveDuplicates();
                for (QuestionPlan.CodingPlan plan : coding) {
                    assertThat(plan.difficulty()).isEqualTo(CodingPatterns.difficulty(level));
                    assertThat(CodingPatterns.forLevel(level)).contains(plan.pattern());
                    patterns.add(plan.pattern().name());
                }
            }
            assertThat(patterns).hasSizeGreaterThan(3);
        }
        assertThat(CodingPatterns.difficulty(Seniority.JUNIOR)).isEqualTo("Easy");
        assertThat(CodingPatterns.difficulty(Seniority.MID)).isEqualTo("Medium");
        assertThat(CodingPatterns.difficulty(Seniority.SENIOR)).isEqualTo("Medium-hard");
    }

    @Test
    void webAndRestApisReplacedOopAndDesignPatterns() {
        assertThat(AssessmentSchema.TOPICS).contains("Web & REST APIs").doesNotContain("OOP & Design Patterns");
        for (Seniority level : Seniority.values()) {
            assertThat(CodeThemes.forLevel(level)).extracting(CodeTheme::topic).contains("Web & REST APIs");
        }
    }

    @Test
    void seniorThemesAreNotJuniorThemes() {
        assertThat(CodeThemes.forLevel(Seniority.SENIOR)).doesNotContainAnyElementsOf(CodeThemes.forLevel(Seniority.JUNIOR));
        assertThat(CodeThemes.forLevel(Seniority.SENIOR)).doesNotContainAnyElementsOf(CodeThemes.forLevel(Seniority.MID));
    }

    @Test
    void differentAssessmentsGetDifferentPlans() {
        assertThat(QuestionPlan.random(Seniority.MID, new Random(1)).describe())
                .isNotEqualTo(QuestionPlan.random(Seniority.MID, new Random(2)).describe());
    }

    @Test
    void describeListsEveryGroupInOrder() {
        QuestionPlan plan = QuestionPlan.random(Seniority.SENIOR, new Random(7));
        String text = plan.describe();

        StoryQuestion story = plan.storyQuestions().getFirst();
        assertThat(text).contains("storyQuestions, in this order:\n1. Topic: " + story.topic() + "."
                + TopicGuides.of(story.topic()).map(g -> " Cover: " + g).orElse("") + " Kind: "
                + story.kind().name() + ": " + story.kind().instruction() + ". Setting: " + story.story().setting()
                + " called " + story.story().company() + ". Your role: " + story.story().role());
        CodeQuestion code = plan.codeQuestions().getFirst();
        assertThat(text).contains("codeQuestions, in this order:\n1. Topic: " + code.topic() + ". Kind: "
                + code.kind().name() + ": " + code.kind().instruction() + ". The snippet is built around: "
                + code.theme() + ".");
        ConceptQuestion concept = plan.conceptQuestions().getFirst();
        assertThat(text).contains("conceptQuestions, in this order:\n1. Topic: " + concept.topic() + "."
                + TopicGuides.of(concept.topic()).map(g -> " Cover: " + g).orElse("") + " Kind: " + concept.kind().name() + ": " + concept.kind().instruction() + ".");
        List<QuestionPlan.CodingPlan> coding = plan.codingQuestions();
        assertThat(text).contains("codingQuestions, in this order:\n1. An original " + coding.get(0).difficulty()
                + " LeetCode-style problem whose solution uses " + coding.get(0).pattern().description() + ".\n2. An original "
                + coding.get(1).difficulty() + " LeetCode-style problem whose solution uses "
                + coding.get(1).pattern().description() + ".");
        assertThat(text).doesNotContain("classic");
        assertThat(text).doesNotContain("You are");
    }

    // --- plans around topics the question bank already supplies ---

    private static List<String> topicsOf(QuestionPlan plan) {
        return Stream.of(
                plan.storyQuestions().stream().map(StoryQuestion::topic),
                plan.codeQuestions().stream().map(CodeQuestion::topic),
                plan.conceptQuestions().stream().map(ConceptQuestion::topic)).flatMap(s -> s).toList();
    }

    @ParameterizedTest
    @EnumSource(Seniority.class)
    void reservedTopicsNeverAppearAndTheOthersStayDifferent(Seniority level) {
        Set<String> reserved = Set.of("Concurrency", "Collections", "Testing");
        for (long seed = 0; seed < 100; seed++) {
            QuestionPlan plan = QuestionPlan.random(level, new Random(seed), reserved,
                    Set.of(AssessmentPart.CODE, AssessmentPart.CONCEPT, AssessmentPart.CODING));

            assertThat(plan.storyQuestions()).isEmpty();
            assertThat(plan.codeQuestions()).hasSize(AssessmentSchema.CODE_QUESTIONS);
            assertThat(plan.conceptQuestions()).hasSize(AssessmentSchema.CONCEPT_QUESTIONS);
            assertThat(plan.codingQuestions()).hasSize(AssessmentSchema.CODING_QUESTIONS);
            assertThat(topicsOf(plan)).hasSize(7).doesNotHaveDuplicates().doesNotContainAnyElementsOf(reserved);
            assertThat(plan.codingQuestions()).extracting(q -> q.pattern().name()).doesNotHaveDuplicates();
        }
    }

    @Test
    void aGroupThatIsNotLiveIsLeftOutOfThePlan() {
        QuestionPlan plan = QuestionPlan.random(Seniority.MID, new Random(3), Set.of("Exceptions"),
                Set.of(AssessmentPart.STORY));

        assertThat(plan.storyQuestions()).hasSize(AssessmentSchema.STORY_QUESTIONS);
        assertThat(plan.codeQuestions()).isEmpty();
        assertThat(plan.conceptQuestions()).isEmpty();
        assertThat(plan.codingQuestions()).isEmpty();
        assertThat(plan.describe()).doesNotContain("Topic: Exceptions").doesNotContain("LeetCode")
                .doesNotContain("codeQuestions");
    }

    @Test
    void anImpossibleReservationThrows() {
        // Nine topics are left, the ten questions of the whole assessment need ten.
        Set<String> reserved = Set.copyOf(AssessmentSchema.TOPICS.subList(0, 5));

        assertThatThrownBy(() -> QuestionPlan.random(Seniority.MID, new Random(1), reserved))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> QuestionPlan.random(Seniority.MID, new Random(1), reserved,
                Set.of(AssessmentPart.STORY, AssessmentPart.CODE, AssessmentPart.CONCEPT)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void anEmptyReservationGivesTheSamePlanAsTheOldOverload() {
        for (long seed = 0; seed < 20; seed++) {
            assertThat(QuestionPlan.random(Seniority.SENIOR, new Random(seed), Set.of()))
                    .isEqualTo(QuestionPlan.random(Seniority.SENIOR, new Random(seed)));
        }
    }

    @Test
    void canPlanCountsTopicsAndCodeThemes() {
        Set<AssessmentPart> all = AssessmentPart.all();

        assertThat(QuestionPlan.canPlan(Seniority.MID, Set.of(), all)).isTrue();
        // Three reserved topics leave eleven: all three groups (ten questions) fit.
        Set<String> three = Set.of("Concurrency", "Collections", "Testing");
        assertThat(QuestionPlan.canPlan(Seniority.MID, three, Set.of(AssessmentPart.CODE, AssessmentPart.CONCEPT)))
                .isTrue();
        assertThat(QuestionPlan.canPlan(Seniority.MID, three, all)).isTrue();
        // Five reserved topics leave nine: the code and concept groups (seven questions) fit, all three groups
        // (ten) do not.
        Set<String> five = Set.copyOf(AssessmentSchema.TOPICS.subList(0, 5));
        assertThat(QuestionPlan.canPlan(Seniority.MID, five, Set.of(AssessmentPart.CODE, AssessmentPart.CONCEPT)))
                .isTrue();
        assertThat(QuestionPlan.canPlan(Seniority.MID, five, all)).isFalse();
        // Coding questions need no topic.
        assertThat(QuestionPlan.canPlan(Seniority.MID, Set.copyOf(AssessmentSchema.TOPICS),
                Set.of(AssessmentPart.CODING))).isTrue();
        // Junior code themes cover seven topics; with five of them taken only two are left for three code questions.
        Set<String> themed = Set.of("Java Language", "Exceptions", "Collections", "Web & REST APIs", "Testing");
        assertThat(QuestionPlan.canPlan(Seniority.JUNIOR, themed, Set.of(AssessmentPart.CODE))).isFalse();
        assertThat(QuestionPlan.canPlan(Seniority.JUNIOR, themed, Set.of(AssessmentPart.CONCEPT))).isTrue();
    }

    private static final List<String> NEW_TOPICS = List.of("Security", "Messaging & Distributed Systems",
            "Build & DevOps");

    @Test
    void newTopicsAreNeverInTheCodeGroupButCanBeInStoriesAndConcepts() {
        for (Seniority level : Seniority.values()) {
            Set<String> storyTopics = new HashSet<>();
            Set<String> conceptTopics = new HashSet<>();
            for (long seed = 0; seed <= 300; seed++) {
                QuestionPlan plan = QuestionPlan.random(level, new Random(seed));
                assertThat(plan.codeQuestions()).extracting(CodeQuestion::topic).doesNotContainAnyElementsOf(NEW_TOPICS);
                assertThat(plan.codingQuestions()).hasSize(AssessmentSchema.CODING_QUESTIONS);
                plan.storyQuestions().forEach(q -> storyTopics.add(q.topic()));
                plan.conceptQuestions().forEach(q -> conceptTopics.add(q.topic()));
            }
            assertThat(storyTopics).containsAll(NEW_TOPICS);
            assertThat(conceptTopics).containsAll(NEW_TOPICS);
        }
    }

    @Test
    void newTopicsHaveNoCodeTheme() {
        assertThat(AssessmentSchema.TOPICS).hasSize(14).containsAll(NEW_TOPICS);
        for (Seniority level : Seniority.values()) {
            assertThat(CodeThemes.forLevel(level)).extracting(CodeTheme::topic).doesNotContainAnyElementsOf(NEW_TOPICS);
        }
    }

    @Test
    void planWithReservedTopicsStaysFeasible() {
        // Only Spring & Hibernate, System Design and the three new topics are free.
        Set<String> reserved = new HashSet<>(AssessmentSchema.TOPICS);
        reserved.removeAll(NEW_TOPICS);
        reserved.removeAll(Set.of("Spring & Hibernate", "System Design"));
        Set<String> free = new HashSet<>(AssessmentSchema.TOPICS);
        free.removeAll(reserved);

        for (Seniority level : Seniority.values()) {
            assertThat(QuestionPlan.canPlan(level, reserved, Set.of(AssessmentPart.STORY))).isTrue();
            assertThat(QuestionPlan.canPlan(level, reserved, Set.of(AssessmentPart.CODE))).isFalse();
            for (long seed = 0; seed < 50; seed++) {
                QuestionPlan plan = QuestionPlan.random(level, new Random(seed), reserved, Set.of(AssessmentPart.STORY));
                assertThat(plan.storyQuestions()).hasSize(AssessmentSchema.STORY_QUESTIONS)
                        .extracting(StoryQuestion::topic).doesNotHaveDuplicates().isSubsetOf(free);
            }
        }
    }

    @Test
    void topicGuidesExistOnlyForTheNewTopicsAndAreShort() {
        assertThat(TopicGuides.topics()).containsExactlyInAnyOrderElementsOf(NEW_TOPICS)
                .isSubsetOf(AssessmentSchema.TOPICS);
        for (String topic : NEW_TOPICS) {
            assertThat(TopicGuides.of(topic)).isPresent();
            assertThat(TopicGuides.of(topic).orElseThrow().length()).isLessThan(500);
        }
        assertThat(TopicGuides.of("Java Language")).isEmpty();
    }

    @Test
    void theGuideIsInStoryAndConceptLinesOnly() {
        Seniority level = Seniority.MID;
        boolean sawStory = false;
        boolean sawConcept = false;
        for (long seed = 0; seed <= 300; seed++) {
            QuestionPlan plan = QuestionPlan.random(level, new Random(seed));
            String text = plan.describeMultipleChoice();
            assertThat(text.lines().filter(l -> l.contains("The snippet is built around")))
                    .noneMatch(l -> l.contains(" Cover: "));
            for (StoryQuestion q : plan.storyQuestions()) {
                if (NEW_TOPICS.contains(q.topic())) {
                    assertThat(text).contains("Topic: " + q.topic() + ". Cover: " + TopicGuides.of(q.topic()).orElseThrow()
                            + " Kind: " + q.kind().name());
                    sawStory = true;
                }
            }
            for (ConceptQuestion q : plan.conceptQuestions()) {
                if (NEW_TOPICS.contains(q.topic())) {
                    assertThat(text).contains("Topic: " + q.topic() + ". Cover: ");
                    sawConcept = true;
                }
            }
            for (CodeQuestion q : plan.codeQuestions()) {
                assertThat(text).doesNotContain("Topic: " + q.topic() + ". Cover: ");
            }
        }
        assertThat(sawStory).isTrue();
        assertThat(sawConcept).isTrue();
    }
}
