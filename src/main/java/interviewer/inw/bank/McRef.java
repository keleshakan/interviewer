package interviewer.inw.bank;

/**
 * The few columns of a stored multiple-choice question that selection needs. Loaded for the whole bank of a level, so
 * it holds no text.
 */
public record McRef(long id, String group, String kind, boolean asksWhatIsWrong, String topic, int timesUsed) {
}
