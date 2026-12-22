package interviewer.inw.assessment;

import interviewer.inw.assessment.AssessmentController.AssessmentView;
import interviewer.inw.assessment.GeneratedAssessment.CodeReviewQuestion;
import interviewer.inw.assessment.GeneratedAssessment.DesignQuestion;
import interviewer.inw.assessment.GeneratedAssessment.MultipleChoiceQuestion;
import interviewer.inw.assessment.GeneratedAssessment.ReviewIssue;
import interviewer.inw.assessment.GeneratedAssessment.RubricItem;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The result panel shows the answer key after grading; the assessment sent before must still not carry any of it. */
class AssessmentViewNoLeakTest {

    @Test
    void theCandidateFacingViewHasNoIssueRubricOrFixText() {
        GeneratedAssessment assessment = new GeneratedAssessment(
                List.of(new MultipleChoiceQuestion("Topic", null, null, "Question", List.of("A", "B", "C", "D"), 1,
                        "Because.")),
                new CodeReviewQuestion("Spring", "Order lookup", "Finds orders.", "class OrderService { }",
                        List.of(new ReviewIssue("SECURITY", "LOCATION_MARKER", "ISSUE_TEXT_MARKER",
                                "FIX_TEXT_MARKER", "PROMPT_GAP_MARKER")), "AI_PROMPT_MARKER"),
                new DesignQuestion("Architecture", "URL shortener", "Design it.", List.of("Short links"),
                        List.of(new RubricItem("RUBRIC_TEXT_MARKER", 3))));

        String json = JsonMapper.builder().build()
                .writeValueAsString(AssessmentView.from("id", Seniority.MID, assessment, null));

        // The developer's request is context for the candidate; the gaps are an answer key.
        assertThat(json).contains("Order lookup", "URL shortener", "AI_PROMPT_MARKER")
                .doesNotContain("LOCATION_MARKER", "ISSUE_TEXT_MARKER", "FIX_TEXT_MARKER", "RUBRIC_TEXT_MARKER",
                        "PROMPT_GAP_MARKER", "promptGap", "issues", "rubric", "fix", "weight", "verdict");
    }

    @Test
    void aQuestionStoredWithoutAnAiPromptHasAnEmptyOneInTheView() {
        GeneratedAssessment assessment = new GeneratedAssessment(
                List.of(new MultipleChoiceQuestion("Topic", null, null, "Question", List.of("A", "B", "C", "D"), 1,
                        "Because.")),
                new CodeReviewQuestion("Spring", "Order lookup", "Finds orders.", "class OrderService { }",
                        List.of(new ReviewIssue("BUG", "find", "d", "f"))),
                new DesignQuestion("Architecture", "URL shortener", "Design it.", List.of("Short links"),
                        List.of(new RubricItem("r", 3))));

        assertThat(AssessmentView.from("id", Seniority.MID, assessment, null).codeReview().aiPrompt()).isEmpty();
    }
}
