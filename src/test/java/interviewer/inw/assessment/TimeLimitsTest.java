package interviewer.inw.assessment;

import interviewer.inw.learning.SectionSeconds;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TimeLimitsTest {

    @Test
    void aScaleOfOneGivesTheProductionLimits() {
        TimeLimits limits = new TimeLimits(1.0);

        // Multiple choice, code review, design: 50, 60 and 65 minutes in total.
        assertThat(limits.limits(Seniority.JUNIOR)).isEqualTo(minutes(20, 15, 15));
        assertThat(limits.limits(Seniority.MID)).isEqualTo(minutes(20, 20, 20));
        assertThat(limits.limits(Seniority.SENIOR)).isEqualTo(minutes(20, 20, 25));
    }

    @Test
    void aSmallerScaleRoundsToWholeMinutes() {
        TimeLimits limits = new TimeLimits(0.5);

        // 20 -> 10.
        assertThat(limits.limits(Seniority.MID)).isEqualTo(minutes(10, 10, 10));
    }

    @Test
    void everySectionGetsAtLeastOneMinute() {
        assertThat(new TimeLimits(0.001).limit(Seniority.JUNIOR, Section.DESIGN)).isEqualTo(Duration.ofMinutes(1));
    }

    @Test
    void theScaleMustBePositive() {
        assertThatThrownBy(() -> new TimeLimits(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TimeLimits(-1)).isInstanceOf(IllegalArgumentException.class);
    }

    private static SectionSeconds minutes(int multipleChoice, int codeReview, int design) {
        return new SectionSeconds(multipleChoice * 60, codeReview * 60, design * 60);
    }
}
