package interviewer.inw.assessment;

/** The steps of generating an assessment, in the order they run; the page shows them as progress. */
public enum GenerationStage {
    WRITING_QUESTIONS("Writing the multiple-choice questions"),
    CHECKING_QUESTIONS("Checking the questions"),
    REVIEWING("Reviewing the questions"),
    REWRITING("Rewriting flagged questions"),
    WRITING_OPEN_QUESTIONS("Writing the code review and design questions");

    private final String label;

    GenerationStage(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
