package interviewer.inw.grading;

import interviewer.inw.learning.AnswerEvaluation;
import interviewer.inw.learning.AssessmentPoints;
import interviewer.inw.learning.AssessmentResult;
import interviewer.inw.learning.GradingStatus;

import java.util.List;

/**
 * What the candidate sees of the coding grading. Never contains test cases.
 *
 * @param coding      one part per coding answer, in question order (older results have one, very old ones none)
 * @param totalPoints the assessment's points out of 100; null until every coding answer is graded, and when one
 *                    could not be graded (see {@link AssessmentPoints#total})
 */
public record EvaluationView(List<Part> coding, Integer totalPoints) {

    /**
     * @param score     the grading score, 0-100
     * @param points    the coding points ({@link AssessmentPoints#coding}); null until graded
     * @param maxPoints the highest points of this answer: 30 (50 in results with a single coding question)
     */
    public record Part(GradingStatus status, Integer score, Integer points, int maxPoints, String feedback,
                       Integer testsPassed, Integer testsTotal, Integer qualityScore) {

        static Part of(AssessmentResult result, AnswerEvaluation e) {
            return new Part(e.getStatus(), e.getScore(), AssessmentPoints.coding(result, e),
                    AssessmentPoints.codingMax(result), e.getFeedback(), e.getTestsPassed(), e.getTestsTotal(),
                    e.getQualityScore());
        }
    }
}
