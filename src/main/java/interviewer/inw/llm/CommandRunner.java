package interviewer.inw.llm;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Runs one external command; split from {@link LlmClient} so tests can answer without a real CLI. */
interface CommandRunner {

    /**
     * @param extraEnv  environment variables to add to the inherited ones
     * @param unsetEnv  names of inherited environment variables the process must not see
     * @param stdin     text written to the process's standard input, then closed
     */
    record Request(List<String> command, Map<String, String> extraEnv, Set<String> unsetEnv, Path workDir,
                   String stdin, Duration timeout) {
    }

    /** {@code timedOut} means the process was killed because it ran longer than the timeout. */
    record Result(int exitCode, String stdout, String stderr, boolean timedOut) {
    }

    /** The process could not be started at all, for example because the command does not exist. */
    class StartFailedException extends IOException {
        public StartFailedException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * @throws StartFailedException  when the process cannot be started; any other {@link IOException} means the
     *                               runner failed around the process (temporary files, reading output)
     * @throws InterruptedException  after the process (and its children) have been killed; the caller restores
     *                               the interrupt flag
     */
    Result run(Request request) throws IOException, InterruptedException;
}
