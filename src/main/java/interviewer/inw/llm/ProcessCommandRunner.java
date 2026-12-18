package interviewer.inw.llm;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Starts a real operating system process. */
class ProcessCommandRunner implements CommandRunner {

    private static final long THREAD_JOIN_MILLIS = 5_000;

    @Override
    public Result run(Request request) throws IOException, InterruptedException {
        // Stderr goes to a file so a chatty process can never fill a pipe and stall.
        Path errorFile = Files.createTempFile("interviewer-stderr-", ".log");
        try {
            ProcessBuilder builder = new ProcessBuilder(request.command());
            builder.directory(request.workDir().toFile());
            builder.redirectError(errorFile.toFile());
            builder.environment().putAll(request.extraEnv());
            builder.environment().keySet().removeIf(
                    key -> request.unsetEnv().stream().anyMatch(key::equalsIgnoreCase));

            Process process;
            try {
                process = builder.start();
            } catch (IOException e) {
                throw new StartFailedException("Could not start " + request.command().get(0), e);
            }
            AtomicReference<String> stdout = new AtomicReference<>("");
            Thread outThread = Thread.ofVirtual().start(() -> stdout.set(read(process.getInputStream())));
            Thread inThread = Thread.ofVirtual().start(() -> write(process.getOutputStream(), request.stdin()));
            try {
                boolean finished = process.waitFor(request.timeout().toMillis(), TimeUnit.MILLISECONDS);
                if (!finished) {
                    kill(process);
                }
                outThread.join(THREAD_JOIN_MILLIS);
                String stderr = new String(Files.readAllBytes(errorFile), StandardCharsets.UTF_8);
                return new Result(finished ? process.exitValue() : -1, stdout.get(), stderr, !finished);
            } catch (InterruptedException e) {
                kill(process);
                throw e;
            } finally {
                inThread.interrupt();
            }
        } finally {
            try {
                Files.deleteIfExists(errorFile);
            } catch (IOException e) {
                // A just-killed process can hold the file for a moment on Windows.
                errorFile.toFile().deleteOnExit();
            }
        }
    }

    /** The CLI starts helper processes of its own, so killing only the parent could leave them running. */
    private static void kill(Process process) {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
        try {
            process.waitFor(THREAD_JOIN_MILLIS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String read(InputStream stream) {
        try (stream) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    private static void write(OutputStream stream, String text) {
        try (stream) {
            stream.write(text.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            // The process ended before reading everything; its exit code and output tell what went wrong.
        }
    }
}
