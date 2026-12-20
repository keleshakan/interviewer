package interviewer.inw.bank;

/** Start was refused. The message is written for the user; {@code code} lets the page react to the reason. */
public class BankStartException extends RuntimeException {

    private final int status;
    private final String code;
    private final Long resetsAt;

    public BankStartException(int status, String code, String message) {
        this(status, code, message, null);
    }

    /** @param resetsAt epoch milliseconds when the usage window starts over; null when unknown */
    public BankStartException(int status, String code, String message, Long resetsAt) {
        super(message);
        this.status = status;
        this.code = code;
        this.resetsAt = resetsAt;
    }

    /** The HTTP status: 400, 403 or 409. */
    public int status() {
        return status;
    }

    public String code() {
        return code;
    }

    public Long resetsAt() {
        return resetsAt;
    }
}
