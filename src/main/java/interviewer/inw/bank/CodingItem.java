package interviewer.inw.bank;

import interviewer.inw.assessment.GeneratedAssessment;

/**
 * A checked coding question ready to be saved.
 *
 * @param pattern the short pattern name, such as "Stack"
 */
public record CodingItem(String pattern, GeneratedAssessment.CodingQuestion question) {
}
