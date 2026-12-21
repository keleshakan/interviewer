package interviewer.inw.learning;

import java.io.Serializable;

/**
 * A number of seconds for each timed section of an assessment: the time used, or the time limit.
 * A section that has not been taken yet is null.
 */
public record SectionSeconds(Integer multipleChoice, Integer codeReview, Integer design) implements Serializable {

    public static final SectionSeconds NONE = new SectionSeconds(null, null, null);

    public SectionSeconds withMultipleChoice(int seconds) {
        return new SectionSeconds(seconds, codeReview, design);
    }

    public SectionSeconds withCodeReview(int seconds) {
        return new SectionSeconds(multipleChoice, seconds, design);
    }

    public SectionSeconds withDesign(int seconds) {
        return new SectionSeconds(multipleChoice, codeReview, seconds);
    }
}
