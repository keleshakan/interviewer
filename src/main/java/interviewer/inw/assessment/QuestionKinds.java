package interviewer.inw.assessment;

import java.util.List;

/**
 * Every kind of multiple-choice question, with the instruction the plan gives the model for it. {@link QuestionPlan}
 * gives the questions of an assessment different kinds, so they don't all ask the same thing, and at most one
 * question asks what is wrong (see {@link Kind#asksWhatIsWrong}).
 */
final class QuestionKinds {

    /**
     * @param name            the kind's name, also the value of the {@code kind} field in the schema
     * @param instruction     what the question asks and what its answers are
     * @param asksWhatIsWrong the question asks for a bug, a cause or a fix; only these kinds may
     *                        (see {@link MultipleChoiceChecks})
     * @param openings        how a story of this kind may begin; empty for code and concept questions
     */
    record Kind(String name, String instruction, boolean asksWhatIsWrong, List<String> openings) {
    }

    private static final String ALERT = "Begin with the alert that went off, including the time.";
    private static final String CHAT = "Begin with a quoted chat message from a named colleague.";
    private static final String COMPLAINT = "Begin with a customer's complaint, quoted.";
    private static final String REVIEW = "Begin with a review comment on a pull request, quoted.";
    private static final String MEETING = "Begin in the middle of a planning meeting.";
    private static final String DASHBOARD = "Begin with a number on a monitoring dashboard.";
    private static final String LOG_LINE = "Begin with a line from a log file.";
    private static final String DEADLINE = "Begin with the deadline the team is facing.";
    private static final String BUG_REPORT = "Begin with the title of a bug report, quoted.";
    private static final String MANAGER = "Begin with what your manager asked you that morning.";

    /** Every opening a story can have; {@link QuestionPlan} never uses one twice in an assessment. */
    static final List<String> OPENINGS = List.of(ALERT, CHAT, COMPLAINT, REVIEW, MEETING, DASHBOARD, LOG_LINE,
            DEADLINE, BUG_REPORT, MANAGER);

    static final List<Kind> CODE = List.of(
            new Kind("predict the output", "ask \"What does this code print?\"; trace the code and double-check the "
                    + "output. If threads make it uncertain, the correct answer says so", false, List.of()),
            new Kind("trace a value", "ask for one value, such as what calculate(5) returns or what total is after "
                    + "the loop; the answers are values", false, List.of()),
            new Kind("compile or run outcome", "ask \"What happens when this code is compiled and run?\"; the answers "
                    + "mix a compile error, an exception and printed output", false, List.of()),
            new Kind("find the bug", "the code has exactly one bug; ask \"What is wrong with this code?\"", true,
                    List.of()),
            new Kind("choose the fix", "the code does not do what it says it should; ask \"Which change makes it "
                    + "work correctly?\"", true, List.of()));

    static final List<Kind> STORY = List.of(
            new Kind("find the cause", "ask for the most likely cause of what happened", true,
                    List.of(ALERT, LOG_LINE, COMPLAINT, BUG_REPORT, DASHBOARD)),
            new Kind("next step", "ask what to do or check first; the answers are concrete actions", false,
                    List.of(ALERT, CHAT, MANAGER, DASHBOARD, DEADLINE)),
            new Kind("predict the outcome", "a change or event is about to happen; ask what the users or the system "
                    + "will see", false, List.of(REVIEW, MEETING, CHAT, DEADLINE)),
            new Kind("choose a design", "ask which approach meets every constraint the story states", false,
                    List.of(MEETING, DEADLINE, MANAGER, CHAT)),
            new Kind("estimate a number", "the story gives the figures; ask for a number calculated from them, such "
                    + "as requests per second, retries or a duration; the answers are numbers with units", false,
                    List.of(DASHBOARD, MEETING, MANAGER, DEADLINE)),
            new Kind("review a change", "the story shows a colleague's change; ask which review comment on it is "
                    + "correct", false, List.of(REVIEW, CHAT, MANAGER)));

    static final List<Kind> CONCEPT = List.of(
            new Kind("concept check", "ask \"Which statement about ... is true?\"", false, List.of()),
            new Kind("best practice", "ask for the correct way to do a common task in a stated situation", false,
                    List.of()),
            new Kind("compare options", "ask which of two APIs or approaches fits a stated requirement", false,
                    List.of()),
            new Kind("API behaviour", "ask what a named JDK, Spring or JPA method, annotation or SQL statement does in a "
                    + "stated case; the answers are behaviours", false, List.of()),
            new Kind("core fact", "ask for one fact of core Java or its platform, such as a default value, a guarantee "
                    + "or a time complexity; the answers are facts of the same kind", false, List.of()));

    private QuestionKinds() {
    }

    static List<String> names(List<Kind> kinds) {
        return kinds.stream().map(Kind::name).toList();
    }

    /** The kind of any group with this name; null for an unknown name. */
    static Kind byName(String name) {
        for (List<Kind> group : List.of(CODE, STORY, CONCEPT)) {
            for (Kind kind : group) {
                if (kind.name().equalsIgnoreCase(name)) {
                    return kind;
                }
            }
        }
        return null;
    }
}
