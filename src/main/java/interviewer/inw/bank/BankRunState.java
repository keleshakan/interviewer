package interviewer.inw.bank;

/** Where the bank generator is. It lives in memory only, so after a restart it is IDLE. */
public enum BankRunState { IDLE, RUNNING, STOPPING, STOPPED, COMPLETED, FAILED }
