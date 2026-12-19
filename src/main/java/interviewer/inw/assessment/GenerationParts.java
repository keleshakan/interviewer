package interviewer.inw.assessment;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The parts of one generation that run side by side (the model calls). Fail fast: the first part that fails ends the
 * wait of the job thread with that part's own exception, and closing cancels (interrupts) every part still running,
 * so no {@code claude} process keeps using quota after a failure or a cancel.
 *
 * <p>Use with try-with-resources on the job thread. Only that thread waits; the workers report nothing themselves.
 */
final class GenerationParts implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(GenerationParts.class);

    private final ExecutorService pool;
    private final List<Part<?>> started = new CopyOnWriteArrayList<>();
    /** One entry per finished part: only a wake-up for the waiting thread, the state is in the parts. */
    private final LinkedBlockingQueue<Part<?>> finished = new LinkedBlockingQueue<>();
    /** The first failure by time, so a sibling interrupted afterwards can never replace the real cause. */
    private final AtomicReference<Throwable> firstFailure = new AtomicReference<>();

    GenerationParts(ExecutorService pool) {
        this.pool = pool;
    }

    /** One model call (or a few steps) running on the pool. */
    final class Part<T> extends FutureTask<T> {

        private final String name;
        private volatile long startedAt;

        private Part(String name, Callable<T> task) {
            super(task);
            this.name = name;
        }

        String name() {
            return name;
        }

        /**
         * The failure is recorded here, before the part counts as done: {@link #done} runs after that, and a waiting
         * thread must never see a finished part without its failure.
         */
        @Override
        protected void setException(Throwable t) {
            if (!isCancelled()) {
                firstFailure.compareAndSet(null, t);
            }
            super.setException(t);
        }

        @Override
        public void run() {
            startedAt = System.nanoTime();
            super.run();
        }

        /** The value of a finished part; call after {@link #awaitAll}. */
        @Override
        public T get() {
            try {
                return super.get();
            } catch (ExecutionException e) {
                throw unwrap(e.getCause());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new GenerationCancelledException();
            }
        }

        @Override
        protected void done() {
            long seconds = startedAt == 0 ? 0 : (System.nanoTime() - startedAt) / 1_000_000_000L;
            if (isCancelled()) {
                // Cancelled by close(): nobody is waiting for it any more, so this is no failure.
                log.debug("Part {} was cancelled after {} s", name, seconds);
            } else {
                try {
                    super.get();
                    log.info("Part {} finished in {} s", name, seconds);
                } catch (ExecutionException e) {
                    log.warn("Part {} failed after {} s: {}", name, seconds, e.getCause().getMessage());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            finished.add(this);
        }
    }

    /** Starts the task on the pool. It must not throw checked exceptions. */
    <T> Part<T> start(String name, Callable<T> task) {
        Part<T> part = new Part<>(name, task);
        started.add(part);
        pool.execute(part);
        return part;
    }

    /**
     * Waits until all the wanted parts are done. If any started part fails first, even one not wanted, its exception
     * is thrown at once. An interrupt of the waiting thread (a cancelled job) throws
     * {@link GenerationCancelledException} with the flag kept.
     */
    void awaitAll(Part<?>... wanted) {
        while (true) {
            failIfAnyFailed();
            if (allDone(wanted)) {
                // Harmless double check: the failure is already recorded in setException, before the part counts as done.
                for (Part<?> part : wanted) {
                    if (!part.isCancelled()) {
                        part.get();
                    }
                }
                return;
            }
            try {
                finished.take();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new GenerationCancelledException();
            }
        }
    }

    /** Does not wait: throws the first failure of any part, if there is one. */
    void failIfAnyFailed() {
        Throwable failure = firstFailure.get();
        if (failure != null) {
            throw unwrap(failure);
        }
    }

    /** Cancels and interrupts every part that is not finished; does not wait for the workers to end. */
    @Override
    public void close() {
        for (Part<?> part : started) {
            part.cancel(true);
        }
    }

    private static boolean allDone(Part<?>[] wanted) {
        for (Part<?> part : wanted) {
            if (!part.isDone()) {
                return false;
            }
        }
        return true;
    }

    private static RuntimeException unwrap(Throwable cause) {
        if (cause instanceof Error error) {
            throw error;
        }
        if (cause instanceof RuntimeException runtime) {
            return runtime;
        }
        return new IllegalStateException("A generation step failed.", cause);
    }
}
