package interviewer.inw.practice;

import interviewer.inw.assessment.AssessmentSchema;
import interviewer.inw.assessment.Seniority;
import interviewer.inw.bank.PracticeBank;
import interviewer.inw.bank.PracticeQuestion;
import interviewer.inw.user.UnknownUserException;
import interviewer.inw.user.UserRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Starts practice sessions from the stored questions and checks answers. Never calls the model: if the bank holds too
 * few questions, the session is shorter and says so.
 */
@Service
public class PracticeService {

    static final int DEFAULT_COUNT = 10;
    static final int MAX_COUNT = 20;
    static final String REPLACED = "This practice session was replaced. Start a new one.";
    /** No longer sent (a repeat gets the first result); kept because the frontend contract test checks it. */
    static final String ALREADY_ANSWERED = "Already answered.";
    static final String EMPTY = "The question bank has no questions for that level and these topics yet.";

    /** The session to keep in the HTTP session and what to send to the browser. */
    record Started(QuizSession session, QuizView view) {
    }

    static final String TOO_MANY_STARTS = "Too many practice sessions started. Please try again later.";
    static final int DEFAULT_MAX_STARTS_PER_HOUR = 30;

    private final PracticeBank bank;
    /** Null only in tests that do not care about unknown users. */
    private final UserRepository users;
    private final StartLimiter limiter;

    @Autowired
    public PracticeService(PracticeBank bank, UserRepository users, Clock clock,
                           @Value("${practice.max-starts-per-hour:30}") int maxStartsPerHour) {
        this.bank = bank;
        this.users = users;
        this.limiter = new StartLimiter(maxStartsPerHour, clock);
    }

    PracticeService(PracticeBank bank) {
        this(bank, null, Clock.systemUTC(), DEFAULT_MAX_STARTS_PER_HOUR);
    }

    Started start(String username, String levelValue, List<String> topicValues, Integer countValue) {
        // Validate first, so a typo does not use up the hourly quota.
        Seniority level = Seniority.fromValue(levelValue == null ? "" : levelValue.strip()).orElseThrow(() ->
                PracticeException.badRequest("Unknown level. Choose junior, mid or senior."));
        int count = countValue == null ? DEFAULT_COUNT : countValue;
        if (count < 1 || count > MAX_COUNT) {
            throw PracticeException.badRequest("Choose between 1 and " + MAX_COUNT + " questions.");
        }
        List<String> topics = topics(topicValues);
        if (!limiter.allow(username)) {
            throw new PracticeException(429, null, TOO_MANY_STARTS);
        }

        List<PracticeQuestion> picked = bank.pick(level, topics, count, username);
        if (picked.isEmpty()) {
            // The bank answers "nothing" for a user it cannot find too; that is a sign-in problem, not an empty bank.
            if (users != null && users.findByUsername(username).isEmpty()) {
                throw new UnknownUserException(username);
            }
            throw new PracticeException(409, "EMPTY", EMPTY);
        }
        List<QuizSession.Item> items = new ArrayList<>();
        List<QuizView.QuizQuestionView> views = new ArrayList<>();
        for (PracticeQuestion q : picked) {
            int number = items.size() + 1;
            items.add(new QuizSession.Item(number, q.bankId(), q.correctIndex(), q.explanation(), q.options().size()));
            views.add(new QuizView.QuizQuestionView(number, q.topic(), blankToNull(q.scenario()),
                    blankToNull(q.code()), q.question(), q.options()));
        }
        QuizSession session = new QuizSession(UUID.randomUUID().toString(), username, QuizSession.PRACTICE,
                level.name(), items);
        boolean shortfall = picked.size() < count;
        String message = shortfall ? "Only " + picked.size() + (picked.size() == 1 ? " question is" : " questions are")
                + " in the bank for these topics at this level." : null;
        return new Started(session, new QuizView(session.id(), session.source(), session.level(), count,
                picked.size(), shortfall, message, List.copyOf(views)));
    }

    /**
     * Checks one answer. {@code current} is whatever the HTTP session holds (null if nothing); it must be this
     * user's session with the same id, otherwise the answer is refused as if there were none.
     */
    QuizView.QuizAnswerResult answer(QuizSession current, String username, String sessionId, Integer number,
                                     Integer answer) {
        if (sessionId == null || number == null || answer == null) {
            throw PracticeException.badRequest("Send the session, the question number and your answer.");
        }
        // A review session shares the HTTP session attribute; it must not be answered here.
        if (current == null || !current.username().equals(username) || !current.id().equals(sessionId)
                || !QuizSession.PRACTICE.equals(current.source())) {
            throw PracticeException.conflict(REPLACED);
        }
        QuizSession.Item item = current.item(number);
        if (item == null) {
            throw PracticeException.badRequest("There is no question " + number + " in this session.");
        }
        if (answer < 0 || answer >= item.optionCount()) {
            throw PracticeException.badRequest("Choose one of the " + item.optionCount() + " options.");
        }
        // A repeat (for example a retry after a lost reply) gets the first result; the key was already shown.
        QuizSession.Recorded recorded = current.record(item, answer);
        if (recorded.first()) {
            // Only an answered question counts as practised, and only once.
            bank.markPracticed(username, item.bankId());
        }
        return new QuizView.QuizAnswerResult(number, recorded.correct(), item.correctIndex(),
                item.explanation(), recorded.answeredCount(), current.total());
    }

    /** Empty or missing means every topic; the names are matched to the fixed list in any letter case. */
    private static List<String> topics(List<String> values) {
        if (values == null || values.isEmpty()) {
            return AssessmentSchema.TOPICS;
        }
        if (values.size() > AssessmentSchema.TOPICS.size()) {
            throw PracticeException.badRequest("Choose at most " + AssessmentSchema.TOPICS.size() + " topics.");
        }
        Set<String> topics = new LinkedHashSet<>();
        for (String value : values) {
            String match = value == null ? null : AssessmentSchema.TOPICS.stream()
                    .filter(t -> t.equalsIgnoreCase(value.strip())).findFirst().orElse(null);
            if (match == null) {
                throw PracticeException.badRequest("Unknown topic: " + (value == null ? "" : abbreviate(value)));
            }
            topics.add(match);
        }
        return List.copyOf(topics);
    }

    private static String abbreviate(String text) {
        String clean = text.strip().replaceAll("\\p{Cntrl}", " ");
        return clean.length() <= 40 ? clean : clean.substring(0, 40) + "...";
    }

    private static String blankToNull(String text) {
        return text == null || text.isBlank() ? null : text;
    }
}
