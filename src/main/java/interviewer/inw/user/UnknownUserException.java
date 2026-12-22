package interviewer.inw.user;

/** A signed-in username that has no user row (for example the user was deleted while the session lived on). */
public class UnknownUserException extends RuntimeException {

    public UnknownUserException(String username) {
        super("Unknown user: " + username);
    }
}
