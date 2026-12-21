package interviewer.inw.assessment;

import interviewer.inw.learning.SectionSeconds;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * The time limits that apply: the production limits from {@link Seniority} multiplied by
 * {@code assessment.time-scale} and rounded to whole minutes (at least one). A scale of 1 gives the production
 * limits; a smaller scale keeps test runs short. The code review and design prompts keep asking for questions sized
 * for the production time, so the questions stay realistic.
 */
@Component
public class TimeLimits {

    private final double scale;

    public TimeLimits(@Value("${assessment.time-scale:1.0}") double scale) {
        if (!(scale > 0)) {
            throw new IllegalArgumentException("assessment.time-scale must be greater than 0, was " + scale);
        }
        this.scale = scale;
    }

    public Duration limit(Seniority level, Section section) {
        long minutes = Math.max(1, Math.round(section.limit(level).toMinutes() * scale));
        return Duration.ofMinutes(minutes);
    }

    /** The limit of every section of {@code level}, in seconds. */
    public SectionSeconds limits(Seniority level) {
        return new SectionSeconds(seconds(level, Section.MULTIPLE_CHOICE), seconds(level, Section.CODE_REVIEW),
                seconds(level, Section.DESIGN));
    }

    private int seconds(Seniority level, Section section) {
        return (int) limit(level, section).toSeconds();
    }
}
