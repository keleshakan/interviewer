package interviewer.inw.assessment;

/**
 * Which stored question went into an assessment. Server-side only: never put into a response.
 *
 * @param type "MC" or "CODING"
 */
public record QuestionRef(String type, long id) {

    public static final String MC = "MC";
    public static final String CODING = "CODING";
}
