package interviewer.inw.assessment;

import java.time.Duration;
import java.util.Arrays;
import java.util.Optional;

/** The timed parts of an assessment, in the order they are taken. Each has its own time limit. */
public enum Section {
    MULTIPLE_CHOICE("mc"),
    CODE_REVIEW("review"),
    DESIGN("design");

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
            case CODE_REVIEW -> level.codeReviewTime();
            case DESIGN -> level.designTime();
        };
    }
}
