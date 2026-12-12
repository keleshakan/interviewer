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

        // 30 minutes in total at every level.
        for (Seniority level : Seniority.values()) {
            assertThat(limits.limits(level)).isEqualTo(minutes(10, 15, 5));
        }
    }

    @Test
    void aSmallerScaleRoundsToWholeMinutes() {
        TimeLimits limits = new TimeLimits(0.5);

        // 10 -> 5, 15 -> 8 (7.5 rounded), 5 -> 3 (2.5 rounded).
        assertThat(limits.limits(Seniority.MID)).isEqualTo(minutes(5, 8, 3));
    }

    @Test
    void everySectionGetsAtLeastOneMinute() {
        assertThat(new TimeLimits(0.001).limit(Seniority.JUNIOR, Section.CLASSIC)).isEqualTo(Duration.ofMinutes(1));
    }

    @Test
    void theScaleMustBePositive() {
        assertThatThrownBy(() -> new TimeLimits(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TimeLimits(-1)).isInstanceOf(IllegalArgumentException.class);
    }

    private static SectionSeconds minutes(int multipleChoice, int coding, int classic) {
        return new SectionSeconds(multipleChoice * 60, coding * 60, classic * 60);
    }
}
