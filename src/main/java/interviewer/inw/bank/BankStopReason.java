package interviewer.inw.bank;

/** Why a run is over; shown on the Settings page. */
public enum BankStopReason { USER, USAGE_THRESHOLD, USAGE_LIMIT, TARGET_REACHED, TOO_MANY_FAILURES, LLM_UNAVAILABLE,
        INTERNAL_ERROR }
