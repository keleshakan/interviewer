package interviewer.inw.learning;

import interviewer.inw.assessment.GeneratedAssessment;

/** A multiple-choice question together with the user's answer (option index, null if unanswered) and its grade. */
public record GradedQuestion(GeneratedAssessment.MultipleChoiceQuestion question, Integer answer, boolean correct) {
}
