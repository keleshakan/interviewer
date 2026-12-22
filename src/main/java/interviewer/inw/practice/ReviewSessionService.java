package interviewer.inw.practice;

import interviewer.inw.learning.Leitner;
import interviewer.inw.learning.QuestionAttempt;
import interviewer.inw.learning.QuestionAttemptRepository;
import interviewer.inw.learning.ReviewItem;
import interviewer.inw.learning.ReviewItemRepository;
import interviewer.inw.learning.ReviewScheduler;
import interviewer.inw.user.UnknownUserException;
import interviewer.inw.user.User;
import interviewer.inw.user.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Starts review sessions from the questions that are due and checks their answers. Questions are rebuilt from the
 * snapshot of the assessment attempt, so the bank is not involved and nothing is written to the attempts or to the
 * bank's served list. Never calls the model.
 */
@Service
public class ReviewSessionService {

    private static final Logger log = LoggerFactory.getLogger(ReviewSessionService.class);

    static final int DEFAULT_COUNT = 10;
    static final int MAX_COUNT = 20;
    static final int OPTIONS = 4;
    static final String REPLACED = "This review session was replaced. Start a new one.";
    static final String NOTHING_DUE = "Nothing is due for review right now.";
    static final String TOO_MANY_STARTS = "Too many review sessions started. Please try again later.";
    /** Due items read per start: more than the cap, so a few unusable snapshots do not shorten the session. */
    private static final int CANDIDATES = MAX_COUNT * 2;

    /** The session to keep in the HTTP session and what to send to the browser. */
    record Started(QuizSession session, QuizView view) {
    }

    private final ReviewItemRepository items;
    private final QuestionAttemptRepository attempts;
    private final UserRepository users;
    private final ReviewScheduler scheduler;
    private final Clock clock;
    private final StartLimiter limiter;
    private final JsonMapper json = JsonMapper.builder().build();

    public ReviewSessionService(ReviewItemRepository items, QuestionAttemptRepository attempts, UserRepository users,
                                ReviewScheduler scheduler, Clock clock,
                                @Value("${review.max-starts-per-hour:30}") int maxStartsPerHour) {
        this.items = items;
        this.attempts = attempts;
        this.users = users;
        this.scheduler = scheduler;
        this.clock = clock;
        this.limiter = new StartLimiter(maxStartsPerHour, clock);
    }

    Started start(String username, Integer countValue) {
        // Validate first, so a typo does not use up the hourly quota.
        int count = countValue == null ? DEFAULT_COUNT : countValue;
        if (count < 1 || count > MAX_COUNT) {
            throw PracticeException.badRequest("Choose between 1 and " + MAX_COUNT + " questions.");
        }
        User user = users.findByUsername(username).orElseThrow(() -> new UnknownUserException(username));
        if (!limiter.allow(username)) {
            throw new PracticeException(429, null, TOO_MANY_STARTS);
        }

        List<ReviewItem> due = items.findDue(user.getId(), clock.instant(), PageRequest.of(0, CANDIDATES));
        Map<Long, QuestionAttempt> snapshots = snapshots(user.getId(), due);
        List<QuizSession.Item> sessionItems = new ArrayList<>();
        List<QuizView.QuizQuestionView> views = new ArrayList<>();
        for (ReviewItem item : due) {
            if (views.size() >= count) {
                break;
            }
            QuestionAttempt attempt = snapshots.get(item.getAttemptId());
            Rebuilt rebuilt = attempt == null ? null : rebuild(attempt);
            if (rebuilt == null) {
                // Ids only, never the question text.
                log.warn("Review item {} skipped: its question snapshot is missing or unusable.", item.getId());
                postponeUnusable(user.getId(), item.getId());
                continue;
            }
            int number = views.size() + 1;
            sessionItems.add(new QuizSession.Item(number, 0, rebuilt.correctIndex(),
                    attempt.getExplanation() == null ? "" : attempt.getExplanation(), rebuilt.options().size(),
                    item.getId()));
            views.add(new QuizView.QuizQuestionView(number, attempt.getTopic(), blankToNull(attempt.getScenario()),
                    blankToNull(attempt.getCode()), attempt.getQuestion(), rebuilt.options()));
        }
        if (views.isEmpty()) {
            throw new PracticeException(409, "NOTHING_DUE", NOTHING_DUE);
        }
        QuizSession session = new QuizSession(UUID.randomUUID().toString(), username, QuizSession.REVIEW, null,
                sessionItems);
        boolean shortfall = views.size() < count;
        String message = shortfall ? "Only " + views.size() + (views.size() == 1 ? " question is" : " questions are")
                + " due for review." : null;
        return new Started(session, new QuizView(session.id(), session.source(), null, count, views.size(),
                shortfall, message, List.copyOf(views)));
    }

    /**
     * Checks one answer and moves the item in the schedule. {@code current} is whatever the HTTP session holds; it must
     * be this user's review session with the same id, otherwise the answer is refused as if there were none.
     */
    QuizView.ReviewAnswerResult answer(QuizSession current, String username, String sessionId, Integer number,
                                       Integer answer) {
        if (sessionId == null || number == null || answer == null) {
            throw PracticeException.badRequest("Send the session, the question number and your answer.");
        }
        if (current == null || !current.username().equals(username) || !current.id().equals(sessionId)
                || !QuizSession.REVIEW.equals(current.source())) {
            throw PracticeException.conflict(REPLACED);
        }
        QuizSession.Item item = current.item(number);
        if (item == null) {
            throw PracticeException.badRequest("There is no question " + number + " in this session.");
        }
        if (answer < 0 || answer >= item.optionCount()) {
            throw PracticeException.badRequest("Choose one of the " + item.optionCount() + " options.");
        }
        // One lock for the mark and the schedule update, so a parallel repeat sees the same box and date. A repeat
        // gets the first result and never moves the schedule again.
        synchronized (current) {
            QuizSession.Recorded recorded = current.record(item, answer);
            // Keyed on "no schedule outcome yet", not on "first": the answer itself is fixed by the first request, but if
            // the schedule update failed then, a repeat tries it again. A failure never hides the answer result.
            if (item.reviewItemId() != null && item.box() == null) {
                try {
                    User user = users.findByUsername(username).orElseThrow(() -> new UnknownUserException(username));
                    scheduler.afterReviewAnswer(user.getId(), item.reviewItemId(), recorded.correct())
                            .ifPresent((Leitner.Step step) -> current.scheduled(item, step.box(), step.dueAt()));
                } catch (RuntimeException e) {
                    log.warn("Review item {} could not be rescheduled: {}", item.reviewItemId(),
                            e.getClass().getSimpleName());
                }
            }
            return new QuizView.ReviewAnswerResult(number, recorded.correct(), item.correctIndex(),
                    item.explanation(), recorded.answeredCount(), current.total(), item.box(), item.nextDueAt());
        }
    }

    /** Takes an unusable item out of the due list for good; a failure here must not break the session start. */
    private void postponeUnusable(Long userId, Long itemId) {
        try {
            scheduler.postponeUnusable(userId, itemId);
        } catch (RuntimeException e) {
            log.warn("Review item {} could not be postponed: {}", itemId, e.getClass().getSimpleName());
        }
    }

    private Map<Long, QuestionAttempt> snapshots(Long userId, List<ReviewItem> due) {
        if (due.isEmpty()) {
            return Map.of();
        }
        List<Long> ids = due.stream().map(ReviewItem::getAttemptId).distinct().toList();
        Map<Long, QuestionAttempt> byId = new HashMap<>();
        for (QuestionAttempt attempt : attempts.findByIdsForUser(ids, userId)) {
            byId.put(attempt.getId(), attempt);
        }
        return byId;
    }

    private record Rebuilt(List<String> options, int correctIndex) {
    }

    /** Re-shuffled options and the new position of the correct one; null when the snapshot cannot be used. */
    private Rebuilt rebuild(QuestionAttempt attempt) {
        if (attempt.getOptionsJson() == null || attempt.getOptionsJson().isBlank()) {
            return null;
        }
        List<String> options;
        try {
            options = json.readValue(attempt.getOptionsJson(), new TypeReference<List<String>>() { });
        } catch (RuntimeException e) {
            return null;
        }
        if (options == null || options.size() != OPTIONS || options.contains(null)
                || options.stream().distinct().count() != options.size()) {
            return null;
        }
        List<String> shuffled = new ArrayList<>(options);
        Collections.shuffle(shuffled);
        int correct = shuffled.indexOf(attempt.getCorrectAnswer());
        return correct < 0 ? null : new Rebuilt(List.copyOf(shuffled), correct);
    }

    private static String blankToNull(String text) {
        return text == null || text.isBlank() ? null : text;
    }
}
