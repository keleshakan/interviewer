package interviewer.inw.assessment;

import interviewer.inw.assessment.CodeThemes.CodeTheme;
import interviewer.inw.assessment.QuestionPlan.CodeQuestion;
import interviewer.inw.assessment.QuestionPlan.ConceptQuestion;
import interviewer.inw.assessment.QuestionPlan.Story;
import interviewer.inw.assessment.QuestionPlan.StoryQuestion;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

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

            assertThat(plan.codeQuestions()).extracting(CodeQuestion::kind)
                    .doesNotHaveDuplicates().isSubsetOf(AssessmentSchema.CODE_KINDS);
            assertThat(plan.conceptQuestions()).extracting(ConceptQuestion::kind)
                    .doesNotHaveDuplicates().isSubsetOf(AssessmentSchema.CONCEPT_KINDS);

            List<Story> stories = new ArrayList<>(plan.storyQuestions().stream().map(StoryQuestion::story).toList());
            stories.add(plan.codingStory());
            if (plan.classicQuestion().story() != null) {
                stories.add(plan.classicQuestion().story());
            }
            assertThat(stories).extracting(Story::setting).doesNotHaveDuplicates();
            assertThat(stories).extracting(Story::role).doesNotHaveDuplicates();
            assertThat(stories).extracting(Story::opening).doesNotHaveDuplicates();
        }
    }

    @Test
    void theClassicQuestionIsOfEveryKindAcrossAssessments() {
        Set<ClassicKind> kinds = EnumSet.noneOf(ClassicKind.class);
        for (long seed = 0; seed < 100; seed++) {
            QuestionPlan.ClassicPlan classic = QuestionPlan.random(Seniority.MID, new Random(seed)).classicQuestion();
            kinds.add(classic.kind());
            if (classic.kind().hasStory()) {
                assertThat(classic.story()).isNotNull();
                assertThat(classic.subject()).isNull();
            } else {
                assertThat(classic.story()).isNull();
                assertThat(classic.kind().subjects()).contains(classic.subject());
            }
        }
        assertThat(kinds).containsExactlyInAnyOrder(ClassicKind.values());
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

        assertThat(text).contains("storyQuestions, in this order:\n1. Topic: " + plan.storyQuestions().getFirst().topic());
        CodeQuestion code = plan.codeQuestions().getFirst();
        assertThat(text).contains("codeQuestions, in this order:\n1. Topic: " + code.topic() + ". Kind: " + code.kind()
                + ". The snippet is built around: " + code.theme() + ".");
        ConceptQuestion concept = plan.conceptQuestions().getFirst();
        assertThat(text).contains("conceptQuestions, in this order:\n1. Topic: " + concept.topic()
                + ". Kind: " + concept.kind() + ".");
        assertThat(text).contains("codingQuestion story: Setting: " + plan.codingStory().setting());
        QuestionPlan.ClassicPlan classic = plan.classicQuestion();
        assertThat(text).contains("classicQuestion: " + classic.kind().label().toLowerCase(Locale.ROOT)
                + " question, ");
        assertThat(text).contains(classic.kind().hasStory() ? "Story: Setting: " + classic.story().setting()
                : "Subject: " + classic.subject() + ".");
        assertThat(text).doesNotContain("You are");
    }
}
