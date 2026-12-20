package interviewer.inw.bank;

import java.util.List;
import java.util.Map;

/**
 * Counts of what is in the bank, for the Settings page. Numbers only: no question text, answer, harness or test ever
 * appears here. Retired questions are left out of every count except {@code retired}.
 */
public record BankStats(int total, int totalMc, int totalCoding, int retired, List<LevelStats> levels) {

    /** @param groups the multiple-choice count per group, in the order story, code, concept */
    public record LevelStats(String level, String levelLabel, int mc, int coding, Map<String, Integer> groups,
                             List<TopicCount> topics, List<PatternCount> patterns) {
    }

    public record TopicCount(String topic, int count) {
    }

    public record PatternCount(String pattern, int count) {
    }
}
