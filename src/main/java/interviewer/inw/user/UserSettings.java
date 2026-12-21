package interviewer.inw.user;

/**
 * The options a user sets on the Settings page.
 *
 * @param timedAssessments whether assessments have time limits; without them the sections never end by themselves
 */
public record UserSettings(boolean timedAssessments) {

    static UserSettings of(User user) {
        return new UserSettings(user.isTimedAssessments());
    }
}
