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

        // 55 minutes in total at every level: 15 for multiple choice and 20 for each coding question.
        for (Seniority level : Seniority.values()) {
            assertThat(limits.limits(level)).isEqualTo(minutes(15, 20, 20));
        }
    }

    @Test
    void aSmallerScaleRoundsToWholeMinutes() {
        TimeLimits limits = new TimeLimits(0.5);

        // 15 -> 8 (7.5 rounded), 20 -> 10.
        assertThat(limits.limits(Seniority.MID)).isEqualTo(minutes(8, 10, 10));
    }

    @Test
    void everySectionGetsAtLeastOneMinute() {
        assertThat(new TimeLimits(0.001).limit(Seniority.JUNIOR, Section.SECOND_CODING)).isEqualTo(Duration.ofMinutes(1));
    }

    @Test
    void theScaleMustBePositive() {
        assertThatThrownBy(() -> new TimeLimits(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TimeLimits(-1)).isInstanceOf(IllegalArgumentException.class);
    }

    private static SectionSeconds minutes(int multipleChoice, int coding, int secondCoding) {
        return new SectionSeconds(multipleChoice * 60, coding * 60, secondCoding * 60);
    }
}
