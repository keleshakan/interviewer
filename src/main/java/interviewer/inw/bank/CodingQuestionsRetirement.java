package interviewer.inw.bank;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Retires the LeetCode-style coding questions left in the bank from before 2026-12-21, when the coding sections were
 * replaced by the code review and design questions. The rows stay in {@code bank_coding_questions} (nothing reads
 * them any more), marked retired so they are clearly out of use. Runs on every start and changes nothing once done;
 * a database that never had the table only logs it.
 */
@Component
public class CodingQuestionsRetirement {

    private static final Logger log = LoggerFactory.getLogger(CodingQuestionsRetirement.class);

    private final JdbcTemplate jdbcTemplate;

    public CodingQuestionsRetirement(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void retireCodingQuestions() {
        try {
            int retired = jdbcTemplate.update("UPDATE bank_coding_questions SET retired = TRUE WHERE retired = FALSE");
            if (retired > 0) {
                log.info("Retired {} coding questions of the question bank", retired);
            }
        } catch (DataAccessException e) {
            log.debug("No coding questions to retire: {}", e.getMessage());
        }
    }
}
