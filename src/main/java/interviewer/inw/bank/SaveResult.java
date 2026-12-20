package interviewer.inw.bank;

/** What saving a batch did: how many rows were added and how many items were already in the bank. */
public record SaveResult(int saved, int duplicates) {
}
