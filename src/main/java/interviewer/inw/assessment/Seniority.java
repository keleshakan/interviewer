package interviewer.inw.assessment;

import java.util.Arrays;
import java.util.Optional;

public enum Seniority {
    JUNIOR("junior", "Junior", "0-2 years of experience. Focus on fundamentals, basic data structures and simple algorithms."),
    MID("mid", "Mid-Level", "2-5 years of experience. Focus on problem solving, clean code and common design patterns."),
    SENIOR("senior", "Senior", "5+ years of experience. Focus on complex algorithms, system design, concurrency and optimization.");

    private final String value;
    private final String label;
    private final String description;

    Seniority(String value, String label, String description) {
        this.value = value;
        this.label = label;
        this.description = description;
    }

    public static Optional<Seniority> fromValue(String value) {
        return Arrays.stream(values()).filter(s -> s.value.equalsIgnoreCase(value)).findFirst();
    }

    public String value() {
        return value;
    }

    public String label() {
        return label;
    }

    public String description() {
        return description;
    }
}
