package interviewer.inw.grading;

import interviewer.inw.learning.AnswerEvaluationRepository;
import interviewer.inw.learning.GradingStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Background grading lives in memory, so a restart interrupts it. On startup nothing is being graded yet,
 * so every PENDING answer left in the database was interrupted and is marked FAILED instead of spinning forever.
 */
@Component
public class GradingCleanup {

    private static final Logger log = LoggerFactory.getLogger(GradingCleanup.class);

    private final AnswerEvaluationRepository evaluationRepository;

    public GradingCleanup(AnswerEvaluationRepository evaluationRepository) {
        this.evaluationRepository = evaluationRepository;
    }

    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void failInterruptedGrading() {
        int count = evaluationRepository.changeStatus(GradingStatus.PENDING, GradingStatus.FAILED);
        if (count > 0) {
            log.info("Marked {} answer(s) whose grading was interrupted by the last shutdown as failed", count);
        }
    }
}
