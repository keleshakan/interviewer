package interviewer.inw.bank;

import java.util.List;

/**
 * What {@code GET /api/bank/generation} returns. Times are epoch milliseconds, percentages whole numbers. Nothing
 * here holds question text.
 */
public record BankGenerationStatus(BankRunState state, BankPhase phase, BankStopReason stopReason, String message,
                                   Options options, Long startedAt, Long finishedAt, long serverNow, Current current,
                                   Run run, LastError lastError, Usage usage) {

    public record Options(List<String> levels, Integer targetMcPerLevel, Integer targetCodingPerLevel) {
    }

    /** The batch being written: {@code kind} is STORY, CODE, CONCEPT or CODING. */
    public record Current(String level, String levelLabel, String kind) {
    }

    public record Run(int batches, int failedBatches, int mcSaved, int codingSaved, int mcRejected,
                      int codingRejected, int duplicates, int consecutiveFailures) {
    }

    public record LastError(String message, long at) {
    }

    /**
     * @param source          CLI, ESTIMATE or NONE
     * @param highestPercent  null when there is no gauge
     * @param blockingWindow  the window at or above the threshold; null while below it
     */
    public record Usage(String source, int thresholdPercent, Integer highestPercent, String blockingWindow,
                        Long observedAt, List<UsageWindow> windows) {
    }

    public record UsageWindow(String window, String label, int usedPercent, Long resetsAt, String status) {
    }
}
