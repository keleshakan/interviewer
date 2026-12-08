package interviewer.inw.grading;

import interviewer.inw.learning.AnswerEvaluation;
import interviewer.inw.learning.GradingStatus;

/**
 * What the candidate sees of the coding and classic grading. Never contains expected points or test cases.
 * A part is null for results saved before background grading existed.
 */
public record EvaluationView(Part coding, Part classic) {

    public record Part(GradingStatus status, Integer score, String feedback,
                       Integer testsPassed, Integer testsTotal, Integer qualityScore) {

        static Part of(AnswerEvaluation e) {
            return e == null ? null : new Part(e.getStatus(), e.getScore(), e.getFeedback(),
                    e.getTestsPassed(), e.getTestsTotal(), e.getQualityScore());
        }
    }
}
