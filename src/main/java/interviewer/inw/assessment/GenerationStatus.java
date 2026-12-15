package interviewer.inw.assessment;

import java.util.List;

/**
 * What the page shows while an assessment is prepared. Never holds questions: the assessment itself is handed out
 * only by {@code POST /api/assessment/start}.
 *
 * @param stages          every stage with its state ("pending", "current", "done" or "skipped"); the page hides
 *                        skipped ones
 * @param stageLabel      the current stage's label; null unless RUNNING
 * @param elapsedSeconds  since the job was created (until it finished)
 * @param typicalSeconds  the average of the last few successful generations of this level; null if none yet
 * @param queuePosition   1-based while QUEUED, else null
 * @param modelBusy       grading is waiting for or using the model, so this generation may take longer
 * @param message         why it failed (safe to show) when FAILED, else null
 */
public record GenerationStatus(
        String jobId,
        String level,
        String levelLabel,
        GenerationJob.Status status,
        GenerationJob.Source source,
        List<StageView> stages,
        String stageLabel,
        long elapsedSeconds,
        Long typicalSeconds,
        Integer queuePosition,
        boolean modelBusy,
        String message
) {

    /** @param state "pending", "current", "done" or "skipped" */
    public record StageView(GenerationStage key, String label, String state) {
    }
}
