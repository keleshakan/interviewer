package interviewer.inw.learning;

import java.io.Serializable;

/**
 * A number of seconds for each timed section of an assessment: the time used, or the time limit.
 * A section that has not been taken yet is null.
 */
public record SectionSeconds(Integer multipleChoice, Integer coding, Integer secondCoding) implements Serializable {

    public static final SectionSeconds NONE = new SectionSeconds(null, null, null);

    public SectionSeconds withMultipleChoice(int seconds) {
        return new SectionSeconds(seconds, coding, secondCoding);
    }

    public SectionSeconds withCoding(int seconds) {
        return new SectionSeconds(multipleChoice, seconds, secondCoding);
    }

    public SectionSeconds withSecondCoding(int seconds) {
        return new SectionSeconds(multipleChoice, coding, seconds);
    }
}
