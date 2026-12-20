package interviewer.inw.bank;

import java.util.List;

/**
 * A checked multiple-choice question ready to be saved.
 *
 * @param group   "story", "code" or "concept"
 * @param options the correct answer first, then the three wrong ones: the order is not stored
 */
public record McItem(String group, String kind, boolean asksWhatIsWrong, String topic, String scenario, String code,
                     String question, List<String> options, String explanation, boolean verifiedByRun) {
}
