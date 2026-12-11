package interviewer.inw.assessment;

import java.time.Duration;
import java.util.Arrays;
import java.util.Optional;

/** The timed parts of an assessment, in the order they are taken. Each has its own time limit. */
public enum Section {
    MULTIPLE_CHOICE("mc"),
    CODING("coding"),
    CLASSIC("classic");

    private final String value;

    Section(String value) {
        this.value = value;
    }

    public static Optional<Section> fromValue(String value) {
        return Arrays.stream(values()).filter(s -> s.value.equals(value)).findFirst();
    }

    /** The name used in the JSON API. */
    public String value() {
        return value;
    }

    public Duration limit(Seniority level) {
        return switch (this) {
            case MULTIPLE_CHOICE -> level.multipleChoiceTime();
            case CODING -> level.codingTime();
            case CLASSIC -> level.classicTime();
        };
    }

    /** The section after this one; the last section has none. */
    public Optional<Section> next() {
        return ordinal() + 1 < values().length ? Optional.of(values()[ordinal() + 1]) : Optional.empty();
    }
}
