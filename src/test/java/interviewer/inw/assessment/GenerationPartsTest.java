package interviewer.inw.assessment;

import interviewer.inw.llm.LlmException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The fail-fast helper with plain threads and latches, no model. */
class GenerationPartsTest {

    private final ExecutorService pool = Executors.newCachedThreadPool();

    @AfterEach
    void cleanUp() {
        Thread.interrupted();
        pool.shutdownNow();
    }

    /** A task that blocks until interrupted and records that it was. */
    private static Callable<String> blocking(CountDownLatch started, CountDownLatch interrupted) {
        return () -> {
            started.countDown();
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException e) {
                interrupted.countDown();
            }
            return "interrupted";
        };
    }

    @Test
    void returnsTheValuesOfAllParts() {
        try (GenerationParts parts = new GenerationParts(pool)) {
            GenerationParts.Part<String> a = parts.start("a", () -> "one");
            GenerationParts.Part<Integer> b = parts.start("b", () -> 2);

            parts.awaitAll(a, b);

            assertThat(a.get()).isEqualTo("one");
            assertThat(b.get()).isEqualTo(2);
        }
    }

    @Test
    void theFirstFailureIsThrownAsItIsAndTheSiblingsAreInterrupted() throws Exception {
        CountDownLatch started = new CountDownLatch(2);
        CountDownLatch interrupted = new CountDownLatch(2);
        LlmException failure = new LlmException("The model's answer was cut off. Please try again.");
        try (GenerationParts parts = new GenerationParts(pool)) {
            GenerationParts.Part<String> one = parts.start("one", blocking(started, interrupted));
            GenerationParts.Part<String> two = parts.start("two", blocking(started, interrupted));
            parts.start("failing", () -> {
                started.await(5, TimeUnit.SECONDS);
                throw failure;
            });

            assertThatThrownBy(() -> parts.awaitAll(one, two)).isSameAs(failure);
        }
        assertThat(interrupted.await(5, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void aFailureOfAPartNotWaitedForEndsTheWaitToo() {
        try (GenerationParts parts = new GenerationParts(pool)) {
            GenerationParts.Part<String> waited = parts.start("waited",
                    blocking(new CountDownLatch(1), new CountDownLatch(1)));
            parts.start("other", () -> {
                throw new AssessmentGenerationException("other failed");
            });

            assertThatThrownBy(() -> parts.awaitAll(waited)).isInstanceOf(AssessmentGenerationException.class)
                    .hasMessage("other failed");
        }
    }

    @Test
    void closingInterruptsTheUnfinishedParts() throws Exception {
        CountDownLatch started = new CountDownLatch(2);
        CountDownLatch interrupted = new CountDownLatch(2);
        try (GenerationParts parts = new GenerationParts(pool)) {
            parts.start("one", blocking(started, interrupted));
            parts.start("two", blocking(started, interrupted));
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(interrupted.await(5, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void interruptingTheWaitingThreadCancelsAndKeepsTheFlag() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        CountDownLatch waiting = new CountDownLatch(1);
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        AtomicBoolean flag = new AtomicBoolean();
        Thread waiter = new Thread(() -> {
            try (GenerationParts parts = new GenerationParts(pool)) {
                GenerationParts.Part<String> part = parts.start("blocked", blocking(started, interrupted));
                waiting.countDown();
                parts.awaitAll(part);
            } catch (RuntimeException e) {
                thrown.set(e);
                flag.set(Thread.currentThread().isInterrupted());
            }
        });
        waiter.start();
        assertThat(waiting.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
        waiter.interrupt();
        waiter.join(5000);

        assertThat(thrown.get()).isInstanceOf(GenerationCancelledException.class);
        assertThat(flag.get()).isTrue();
        assertThat(interrupted.await(5, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void failIfAnyFailedDoesNotWaitAndThrowsOnlyAfterAFailure() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        try (GenerationParts parts = new GenerationParts(pool)) {
            GenerationParts.Part<String> part = parts.start("slow", () -> {
                release.await(5, TimeUnit.SECONDS);
                throw new LlmException("down");
            });

            parts.failIfAnyFailed();
            release.countDown();
            assertThatThrownBy(() -> parts.awaitAll(part)).hasMessage("down");
            assertThatThrownBy(parts::failIfAnyFailed).isInstanceOf(LlmException.class).hasMessage("down");
        }
    }

    @Test
    void anErrorIsRethrownAsItIs() {
        AssertionError error = new AssertionError("boom");
        try (GenerationParts parts = new GenerationParts(pool)) {
            GenerationParts.Part<String> part = parts.start("error", () -> {
                throw error;
            });

            assertThatThrownBy(() -> parts.awaitAll(part)).isSameAs(error);
        }
    }

    @Test
    void aCheckedExceptionIsWrapped() {
        try (GenerationParts parts = new GenerationParts(pool)) {
            GenerationParts.Part<String> part = parts.start("checked", () -> {
                throw new java.io.IOException("disk");
            });

            assertThatThrownBy(() -> parts.awaitAll(part)).isInstanceOf(IllegalStateException.class)
                    .hasCauseInstanceOf(java.io.IOException.class);
        }
    }
}
