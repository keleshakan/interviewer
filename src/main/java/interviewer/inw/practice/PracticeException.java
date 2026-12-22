package interviewer.inw.practice;

/** A practice request that cannot be served; the controller turns it into the status and {"message"} body. */
public class PracticeException extends RuntimeException {

    private final int status;
    private final String code;

    PracticeException(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    static PracticeException badRequest(String message) {
        return new PracticeException(400, null, message);
    }

    static PracticeException conflict(String message) {
        return new PracticeException(409, null, message);
    }

    public int status() {
        return status;
    }

    /** A machine-readable reason the page can act on, or null. */
    public String code() {
        return code;
    }
}
