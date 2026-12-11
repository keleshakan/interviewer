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

        assertThat(limits.limits(Seniority.JUNIOR)).isEqualTo(minutes(15, 20, 10));
        assertThat(limits.limits(Seniority.MID)).isEqualTo(minutes(20, 30, 15));
        assertThat(limits.limits(Seniority.SENIOR)).isEqualTo(minutes(25, 45, 20));
    }

    @Test
    void theTestPhaseScaleRoundsToWholeMinutes() {
        TimeLimits limits = new TimeLimits(0.25);

        // 12, 17 and 22 minutes in total.
        assertThat(limits.limits(Seniority.JUNIOR)).isEqualTo(minutes(4, 5, 3));
        assertThat(limits.limits(Seniority.MID)).isEqualTo(minutes(5, 8, 4));
        assertThat(limits.limits(Seniority.SENIOR)).isEqualTo(minutes(6, 11, 5));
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
