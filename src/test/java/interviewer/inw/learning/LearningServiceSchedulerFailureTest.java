package interviewer.inw.learning;

import interviewer.inw.assessment.Seniority;
import interviewer.inw.user.User;
import interviewer.inw.user.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The review schedule is a side effect of {@link LearningService#record}: it runs after the commit and never breaks it. */
class LearningServiceSchedulerFailureTest {

    private final AssessmentResultRepository results = mock(AssessmentResultRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final ReviewScheduler scheduler = mock(ReviewScheduler.class);
    private final LearningService service = new LearningService(results, null, users, Clock.systemUTC(), scheduler);

    private AssessmentResult saved;

    private void stub() {
        when(users.findByUsername("ada")).thenReturn(Optional.of(new User("ada", "x")));
        when(results.save(any())).thenAnswer(i -> {
            saved = i.getArgument(0);
            return saved;
        });
        doThrow(new IllegalStateException("scheduler down")).when(scheduler).afterRecord(any(), any());
    }

    private void record() {
        service.record("ada", Seniority.MID, List.of(), null, "r", null, "d", new SectionSeconds(1, 2, 3), FocusLoss.NONE);
    }

    @Test
    void aThrowingSchedulerWithoutATransactionStillLeavesTheResultSaved() {
        stub();

        record();

        verify(results).save(any());
        verify(scheduler).afterRecord(any(), any());
        assertThat(saved.getEvaluations()).hasSize(2);
    }

    @Test
    void insideATransactionTheSchedulerRunsOnlyAfterTheCommitAndItsFailureIsSwallowed() {
        stub();
        TransactionSynchronizationManager.initSynchronization();
        try {
            record();

            verify(scheduler, never()).afterRecord(any(), any());
            List<TransactionSynchronization> synchronizations = TransactionSynchronizationManager.getSynchronizations();
            assertThat(synchronizations).hasSize(1);
            synchronizations.getFirst().afterCommit();
            verify(scheduler).afterRecord(any(), any());
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
        assertThat(saved.getEvaluations()).hasSize(2);
    }
}
