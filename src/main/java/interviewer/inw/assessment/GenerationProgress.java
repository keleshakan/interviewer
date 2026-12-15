package interviewer.inw.assessment;

/**
 * Told by {@link AssessmentGenerator} when each stage starts. Throwing {@link GenerationCancelledException} from
 * {@link #stage} stops the generation there, which is how a cancelled job ends between two model calls.
 */
@FunctionalInterface
public interface GenerationProgress {

    /** For callers that do not follow the progress. */
    GenerationProgress NONE = stage -> {
    };

    void stage(GenerationStage stage);
}
