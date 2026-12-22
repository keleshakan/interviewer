package interviewer.inw.bank;

import interviewer.inw.assessment.Seniority;
import interviewer.inw.user.User;
import interviewer.inw.user.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.function.Supplier;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Serves stored questions for practice mode. Reads only: nothing is generated. Practice is recorded as servings of
 * type {@link BankServing#PRACTICE}, so the assessments, which read only {@link BankServing#MC}, are not affected.
 *
 * <p>Like {@link BankQuestionSource}, every servings row is written in its own transaction.
 */
@Service
public class PracticeBank {

    private static final Logger log = LoggerFactory.getLogger(PracticeBank.class);

    private final BankMultipleChoiceRepository multipleChoice;
    private final BankServingRepository servings;
    private final UserRepository users;
    private final Clock clock;
    private final TransactionTemplate transactions;
    /** A supplier, because a {@code ThreadLocalRandom} must not be shared between threads. */
    private final Supplier<Random> random;

    @Autowired
    public PracticeBank(BankMultipleChoiceRepository multipleChoice, BankServingRepository servings,
                        UserRepository users, Clock clock, PlatformTransactionManager transactionManager) {
        this(multipleChoice, servings, users, clock, transactionManager, ThreadLocalRandom::current);
    }

    PracticeBank(BankMultipleChoiceRepository multipleChoice, BankServingRepository servings, UserRepository users,
                 Clock clock, PlatformTransactionManager transactionManager, Supplier<Random> random) {
        this.multipleChoice = multipleChoice;
        this.servings = servings;
        this.users = users;
        this.clock = clock;
        this.transactions = new TransactionTemplate(transactionManager);
        this.random = random;
    }

    /**
     * Up to {@code count} questions of the level and topics, preferring ones the user has not seen in an assessment
     * or practised. Fewer (or none) when the bank holds fewer. Does not mark anything: only answered questions count
     * as practised, see {@link #markPracticed}.
     */
    public List<PracticeQuestion> pick(Seniority level, List<String> topics, int count, String username) {
        Optional<User> user = username == null ? Optional.empty() : users.findByUsername(username);
        if (user.isEmpty() || topics == null || topics.isEmpty() || count < 1) {
            return List.of();
        }
        List<McRef> candidates = multipleChoice.practiceRefs(level, topics);
        Map<Long, Integer> times = new HashMap<>();
        for (Object[] row : servings.servedCounts(user.get().getId(), List.of(BankServing.MC, BankServing.PRACTICE))) {
            times.merge((Long) row[0], (Integer) row[1], Integer::sum);
        }
        Random rnd = random.get();
        List<Long> ids = PracticeSelection.select(candidates, times, count, rnd);
        Map<Long, BankMultipleChoice> rows = multipleChoice.findAllById(ids).stream()
                .collect(Collectors.toMap(BankMultipleChoice::getId, Function.identity()));
        List<PracticeQuestion> questions = new ArrayList<>();
        for (Long id : ids) {
            BankMultipleChoice row = rows.get(id);
            if (row == null) {
                continue;
            }
            var mc = BankQuestionSource.toMultipleChoice(row, rnd);
            questions.add(new PracticeQuestion(id, mc.topic(), mc.scenario(), mc.code(), mc.question(), mc.options(),
                    mc.correctOptionIndex(), mc.explanation()));
        }
        return questions;
    }

    /** Records that the user answered this question in practice. A failure is logged and never reaches the user. */
    public void markPracticed(String username, long questionId) {
        if (username == null) {
            return;
        }
        try {
            Optional<User> user = users.findByUsername(username);
            if (user.isEmpty()) {
                return;
            }
            Instant now = clock.instant();
            try {
                transactions.executeWithoutResult(status -> upsert(user.get(), questionId, now));
            } catch (DataIntegrityViolationException e) {
                // Another request inserted the same row first; this one is then an update.
                transactions.executeWithoutResult(status -> upsert(user.get(), questionId, now));
            }
        } catch (RuntimeException e) {
            log.warn("Recording a practised question failed: {}", e.getClass().getSimpleName());
        }
    }

    private void upsert(User user, long questionId, Instant now) {
        Optional<BankServing> existing = servings.findByUserIdAndQuestionTypeAndQuestionId(user.getId(),
                BankServing.PRACTICE, questionId);
        if (existing.isPresent()) {
            existing.get().served(now);
        } else {
            servings.saveAndFlush(new BankServing(user, BankServing.PRACTICE, questionId, now));
        }
    }
}
