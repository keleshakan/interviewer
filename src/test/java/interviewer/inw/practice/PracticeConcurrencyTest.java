package interviewer.inw.practice;

import interviewer.inw.bank.PracticeBank;
import interviewer.inw.bank.PracticeQuestion;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PracticeConcurrencyTest {

    @Test
    void parallelAnswersToTheSameQuestionAllGetTheSameResultAndCountOnce() throws Exception {
        PracticeBank bank = mock(PracticeBank.class);
        when(bank.pick(any(), any(), anyInt(), anyString())).thenReturn(List.of(
                new PracticeQuestion(7L, "Collections", null, "", "Q?", List.of("a", "b", "c", "d"), 1, "Why")));
        PracticeService service = new PracticeService(bank);
        QuizSession session = service.start("ada", "mid", null, 1).session();

        int threads = 8;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<QuizView.QuizAnswerResult> results = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    results.add(service.answer(session, "ada", session.id(), 1, 1));
                    return null;
                }));
            }
            ready.await();
            go.countDown();
            for (Future<?> f : futures) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(results).hasSize(threads);
        assertThat(results).allSatisfy(r -> assertThat(r).isEqualTo(results.getFirst()));
        verify(bank, times(1)).markPracticed("ada", 7L);
    }
}
