package interviewer.inw.learning;

import interviewer.inw.user.User;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Keeps the review items of a user up to date: from the questions of a submitted assessment and from the answers of a
 * review session. Never calls the model.
 *
 * <p>Every write runs in its own small transaction, so a failure here (a unique-key race, an optimistic lock) never
 * reaches the caller's transaction.
 */
@Service
public class ReviewScheduler {

    private static final Logger log = LoggerFactory.getLogger(ReviewScheduler.class);

    /** How far an item with an unusable snapshot is pushed out of the due list. */
    static final Duration UNUSABLE_POSTPONE = Duration.ofDays(365);

    private final ReviewItemRepository items;
    private final Clock clock;
    private final TransactionOperations tx;

    @Autowired
    public ReviewScheduler(ReviewItemRepository items, Clock clock, PlatformTransactionManager transactionManager) {
        this(items, clock, newTransaction(transactionManager));
    }

    /** For tests without a database: pass {@code TransactionOperations.withoutTransaction()}. */
    ReviewScheduler(ReviewItemRepository items, Clock clock, TransactionOperations tx) {
        this.items = items;
        this.clock = clock;
        this.tx = tx;
    }

    private static TransactionTemplate newTransaction(PlatformTransactionManager manager) {
        TransactionTemplate template = new TransactionTemplate(manager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return template;
    }

    /**
     * Called by {@code LearningService.record} after its transaction committed, with the saved result (the attempts
     * have ids). A wrong or unanswered question creates its item or sends it back to box 1; a correct one only advances
     * an item that exists. Attempts without a stored option list are old rows and never create items. One failing
     * attempt is logged (ids only) and does not stop the others.
     */
    public void afterRecord(User user, AssessmentResult saved) {
        Instant now = clock.instant();
        for (QuestionAttempt attempt : saved.getAttempts()) {
            if (attempt.getOptionsJson() == null || attempt.getId() == null) {
                continue;
            }
            try {
                recordAttempt(user, attempt, now);
            } catch (RuntimeException e) {
                log.warn("Review item for attempt {} of user {} could not be updated: {}", attempt.getId(),
                        user.getId(), e.getClass().getSimpleName());
            }
        }
    }

    private void recordAttempt(User user, QuestionAttempt attempt, Instant now) {
        String hash = QuestionFingerprint.of(attempt.getScenario(), attempt.getCode(), attempt.getQuestion());
        try {
            tx.executeWithoutResult(status -> applyAttempt(user, attempt, hash, now));
        } catch (DataIntegrityViolationException | ObjectOptimisticLockingFailureException e) {
            // A parallel submit created or changed the same item first: apply this attempt to the row that is there now.
            tx.executeWithoutResult(status -> applyAttempt(user, attempt, hash, now));
        }
    }

    private void applyAttempt(User user, QuestionAttempt attempt, String hash, Instant now) {
        Optional<ReviewItem> existing = items.findByUserIdAndContentHash(user.getId(), hash);
        if (!attempt.isCorrect()) {
            if (existing.isPresent()) {
                existing.get().missedAgain(attempt.getId(), now);
                items.saveAndFlush(existing.get());
            } else {
                // Flushed here so a unique-key clash surfaces inside this transaction, where it is handled.
                items.saveAndFlush(new ReviewItem(user, hash, attempt.getId(), now));
            }
        } else if (existing.isPresent()) {
            existing.get().advance(now);
            items.saveAndFlush(existing.get());
        }
    }

    /**
     * Applies one review answer to the owner's item. Empty when the item is gone (the answer is still shown, there is
     * just nothing to schedule). An item that is not due any more, or that another session just changed, keeps its
     * current box and date.
     */
    public Optional<Leitner.Step> afterReviewAnswer(Long userId, Long itemId, boolean correct) {
        Instant now = clock.instant();
        try {
            return tx.execute(status -> items.findByIdAndUserId(itemId, userId).map(item -> {
                item.reviewed(correct, now);
                items.saveAndFlush(item);
                return new Leitner.Step(item.getLeitnerBox(), item.getDueAt());
            }));
        } catch (ObjectOptimisticLockingFailureException e) {
            // Someone else updated the item between our read and write: theirs counts, ours is dropped.
            return tx.execute(status -> items.findByIdAndUserId(itemId, userId)
                    .map(item -> new Leitner.Step(item.getLeitnerBox(), item.getDueAt())));
        }
    }

    /**
     * Pushes an item whose question cannot be rebuilt a year out, so it stops counting as due and stops taking a place
     * among the items a session reads. A new miss of the same question brings it back.
     */
    public void postponeUnusable(Long userId, Long itemId) {
        Instant until = clock.instant().plus(UNUSABLE_POSTPONE);
        try {
            tx.executeWithoutResult(status -> items.findByIdAndUserId(itemId, userId).ifPresent(item -> {
                item.postponeTo(until);
                items.saveAndFlush(item);
            }));
        } catch (ObjectOptimisticLockingFailureException e) {
            log.warn("Review item {} could not be postponed: it was changed at the same time.", itemId);
        }
    }

    @Transactional(readOnly = true)
    public ReviewSummary summary(Long userId) {
        Instant now = clock.instant();
        List<Integer> boxes = new ArrayList<>(List.of(0, 0, 0, 0, 0));
        for (Object[] row : items.countPerBox(userId)) {
            int box = ((Number) row[0]).intValue();
            if (box >= Leitner.MIN_BOX && box <= Leitner.MAX_BOX) {
                boxes.set(box - 1, ((Number) row[1]).intValue());
            }
        }
        return new ReviewSummary(items.countByUserIdAndDueAtLessThanEqual(userId, now), items.countByUserId(userId),
                items.findNextDueAfter(userId, now), List.copyOf(boxes));
    }
}
