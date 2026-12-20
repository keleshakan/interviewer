package interviewer.inw.bank;

import interviewer.inw.assessment.Seniority;

import java.util.List;

/**
 * What one run of the bank generator should do.
 *
 * @param targetMcPerLevel     stop adding multiple-choice questions to a level that holds this many; null = no limit
 * @param targetCodingPerLevel the same for coding questions
 * @param acknowledgeNoGauge   the user accepts a run without a usage figure (it still stops at the CLI's own limit)
 */
public record BankRunOptions(List<Seniority> levels, Integer targetMcPerLevel, Integer targetCodingPerLevel,
                             boolean acknowledgeNoGauge) {
}
