package interviewer.inw.learning;

import java.io.Serializable;

/**
 * How often the candidate left the assessment page during the timed sections (switched tab, window or
 * application), and for how many seconds in total. Recorded only, never scored.
 */
public record FocusLoss(int timesLeft, int secondsAway) implements Serializable {

    public static final FocusLoss NONE = new FocusLoss(0, 0);
}
