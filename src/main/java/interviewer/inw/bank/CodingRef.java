package interviewer.inw.bank;

/** The few columns of a stored coding question that selection needs; no text and no hidden tests. */
public record CodingRef(long id, String pattern, int timesUsed) {
}
