package interviewer.inw.learning;

import interviewer.inw.assessment.GeneratedAssessment;
import interviewer.inw.assessment.Seniority;
import interviewer.inw.learning.LearningOverview.TopicStatus;
import interviewer.inw.learning.LearningOverview.TopicSummary;
import interviewer.inw.user.UnknownUserException;
import interviewer.inw.user.User;
import interviewer.inw.user.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class LearningService {

    private static final Logger log = LoggerFactory.getLogger(LearningService.class);

    private static final int STRONG_PERCENT = 80;
    private static final int PRACTICE_PERCENT = 50;
    private static final int TOPICS_IN_SUMMARY = 3;
    /** The history lists this many results at most: it loads their evaluations, which hold long texts. */
    static final int MAX_RESULTS = 100;

    private final AssessmentResultRepository resultRepository;
    private final QuestionAttemptRepository attemptRepository;
    private final UserRepository userRepository;
    private final Clock clock;
    private final ReviewScheduler reviewScheduler;
    private final JsonMapper json = JsonMapper.builder().build();

    public LearningService(AssessmentResultRepository resultRepository, QuestionAttemptRepository attemptRepository,
                           UserRepository userRepository, Clock clock, ReviewScheduler reviewScheduler) {
        this.resultRepository = resultRepository;
        this.attemptRepository = attemptRepository;
        this.userRepository = userRepository;
        this.clock = clock;
        this.reviewScheduler = reviewScheduler;
    }

    /**
     * Saves a submitted assessment: the graded multiple-choice questions, and the code review and design answers as
     * PENDING evaluations for background grading. Each evaluation keeps its question as it was asked, including the
     * planted issues or the rubric, so the result page can show them once it is graded.
     *
     * @param codeReviewAnswer the candidate's review of the code
     * @param designAnswer     the candidate's design
     * @param timeUsed         seconds spent in each section
     * @param focusLoss        how often and how long the candidate left the page
     * @return the id of the saved result
     */
    @Transactional
    public Long record(String username, Seniority seniority, List<GradedQuestion> graded,
                       GeneratedAssessment.CodeReviewQuestion codeReview, String codeReviewAnswer,
                       GeneratedAssessment.DesignQuestion design, String designAnswer,
                       SectionSeconds timeUsed, FocusLoss focusLoss) {
        User user = findUser(username);
        int correct = (int) graded.stream().filter(GradedQuestion::correct).count();
        AssessmentResult result = new AssessmentResult(user, seniority, correct, graded.size(), clock.instant());
        result.setTimeUsed(timeUsed);
        result.setFocusLoss(focusLoss);
        for (int i = 0; i < graded.size(); i++) {
            GradedQuestion g = graded.get(i);
            GeneratedAssessment.MultipleChoiceQuestion q = g.question();
            result.addAttempt(new QuestionAttempt(i + 1, q.topic(), q.scenario(), q.code(), q.question(),
                    optionText(q, g.answer()), q.options().get(q.correctOptionIndex()), g.correct(), q.explanation(),
                    json.writeValueAsString(q.options())));
        }
        result.addEvaluation(evaluation(AnswerType.CODE_REVIEW, codeReviewAnswer, codeReview));
        result.addEvaluation(evaluation(AnswerType.DESIGN, designAnswer, design));
        AssessmentResult saved = resultRepository.save(result);
        scheduleReviewAfterCommit(user, saved);
        return saved.getId();
    }

    /**
     * The review items are a side effect: they run after the result is committed and can never fail or roll it back. A
     * failure is logged with ids only; the items are then simply missing for that submit.
     */
    private void scheduleReviewAfterCommit(User user, AssessmentResult saved) {
        Runnable task = () -> {
            try {
                reviewScheduler.afterRecord(user, saved);
            } catch (RuntimeException e) {
                log.warn("Review items for result {} of user {} could not be updated: {}", saved.getId(), user.getId(),
                        e.getClass().getSimpleName());
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    task.run();
                }
            });
        } else {
            task.run();
        }
    }

    /** Due and total review questions and the box counts; zeros for a user without mistakes. */
    @Transactional(readOnly = true)
    public ReviewSummary reviewSummary(String username) {
        return reviewScheduler.summary(findUser(username).getId());
    }

    @Transactional(readOnly = true)
    public LearningOverview overview(String username) {
        User user = findUser(username);
        List<QuestionAttempt> attempts = attemptRepository.findAllForUser(user.getId());
        List<Integer> totals = resultRepository.findAllWithEvaluationsForUser(user.getId()).stream()
                .map(AssessmentPoints::total)
                .filter(Objects::nonNull)
                .toList();
        Integer averagePoints = totals.isEmpty() ? null
                : (int) Math.round(totals.stream().mapToInt(Integer::intValue).average().orElse(0));

        long assessmentCount = attempts.stream().map(a -> a.getResult().getId()).distinct().count();
        long correctCount = attempts.stream().filter(QuestionAttempt::isCorrect).count();

        Map<String, List<QuestionAttempt>> byTopic = attempts.stream()
                .collect(Collectors.groupingBy(QuestionAttempt::getTopic));
        List<TopicSummary> topics = byTopic.entrySet().stream()
                .map(entry -> summarize(entry.getKey(), entry.getValue()))
                .sorted(Comparator.comparingInt(TopicSummary::percent)
                        .thenComparing(Comparator.comparingLong(TopicSummary::attempts).reversed()))
                .toList();

        return new LearningOverview(assessmentCount, attempts.size(), correctCount, averagePoints, totals.size(),
                attempts.isEmpty() ? null : summaryText(topics), topics);
    }

    /** The user's past assessments, newest first; empty for a new user. */
    @Transactional(readOnly = true)
    public List<ResultSummary> results(String username) {
        User user = findUser(username);
        List<Long> ids = resultRepository.findNewestIdsForUser(user.getId(), PageRequest.of(0, MAX_RESULTS));
        if (ids.isEmpty()) {
            return List.of();
        }
        Map<Long, AssessmentResult> byId = resultRepository.findAllWithEvaluationsByIdIn(ids).stream()
                .collect(Collectors.toMap(AssessmentResult::getId, Function.identity()));
        return ids.stream()
                .map(byId::get)
                .filter(Objects::nonNull)
                .map(ResultSummary::of)
                .toList();
    }

    /** Points, accuracy per topic and time per section over the user's whole history; empty lists for a new user. */
    @Transactional(readOnly = true)
    public TrendsView trends(String username) {
        User user = findUser(username);
        return Trends.build(resultRepository.findTrendRowsForUser(user.getId()),
                resultRepository.findTrendEvaluationsForUser(user.getId()),
                attemptRepository.findTrendRowsForUser(user.getId()));
    }

    /** One result with its questions; empty for an unknown id and for another user's result, so the two look alike. */
    @Transactional(readOnly = true)
    public Optional<ResultDetail> result(String username, Long id) {
        User user = findUser(username);
        return resultRepository.findById(id)
                .filter(result -> Objects.equals(result.getUser().getId(), user.getId()))
                .map(result -> ResultDetail.of(result,
                        result.getAttempts().stream().map(this::questionDetail).toList()));
    }

    private ResultDetail.QuestionDetail questionDetail(QuestionAttempt a) {
        return new ResultDetail.QuestionDetail(a.getQuestionNumber(), a.getTopic(), a.getScenario(), a.getCode(),
                a.getQuestion(), parseOptions(a.getOptionsJson()), a.getYourAnswer(), a.getCorrectAnswer(),
                a.isCorrect(), a.getExplanation());
    }

    /** Null for old rows and for text that is not a JSON array of strings: history must not fail on one bad row. */
    private List<String> parseOptions(String optionsJson) {
        if (optionsJson == null || optionsJson.isBlank()) {
            return null;
        }
        try {
            List<String> options = json.readValue(optionsJson, new TypeReference<List<String>>() { });
            return options == null || options.isEmpty() || options.contains(null) ? null : options;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private AnswerEvaluation evaluation(AnswerType type, String answer, Object question) {
        AnswerEvaluation evaluation = new AnswerEvaluation(type, answer == null ? "" : answer);
        if (question != null) {
            evaluation.attachQuestion(json.writeValueAsString(question));
        }
        return evaluation;
    }

    private User findUser(String username) {
        return userRepository.findByUsername(username)
                .orElseThrow(() -> new UnknownUserException(username));
    }

    private static String optionText(GeneratedAssessment.MultipleChoiceQuestion q, Integer answer) {
        return answer != null && answer >= 0 && answer < q.options().size() ? q.options().get(answer) : null;
    }

    private static TopicSummary summarize(String topic, List<QuestionAttempt> attempts) {
        long correct = attempts.stream().filter(QuestionAttempt::isCorrect).count();
        int percent = (int) Math.round(correct * 100.0 / attempts.size());
        TopicStatus status = percent >= STRONG_PERCENT ? TopicStatus.STRONG
                : percent >= PRACTICE_PERCENT ? TopicStatus.PRACTICE
                : TopicStatus.FOCUS;
        String feedback = switch (status) {
            case STRONG -> "You answer " + topic + " questions reliably. Keep it sharp with harder scenarios.";
            case PRACTICE -> "You get some " + topic + " questions right. Practise this topic to close the gaps.";
            case FOCUS -> topic + " is one of your weakest areas. Revisit its fundamentals before your next assessment.";
        };
        return new TopicSummary(topic, attempts.size(), correct, percent, status, feedback);
    }

    /** Overall advice, based on the topics sorted weakest first. Shown on the dashboard and the learning page. */
    private static String summaryText(List<TopicSummary> topics) {
        List<String> focus = topicsWith(topics, TopicStatus.FOCUS);
        if (!focus.isEmpty()) {
            return "Focus next on " + String.join(", ", focus) + ". Study these topics before your next assessment.";
        }
        List<String> practice = topicsWith(topics, TopicStatus.PRACTICE);
        if (!practice.isEmpty()) {
            return "Good progress. Practise " + String.join(", ", practice) + " to turn them into strengths.";
        }
        return "Great work: every topic you have been tested on is strong. Try a harder seniority level next.";
    }

    private static List<String> topicsWith(List<TopicSummary> topics, TopicStatus status) {
        return topics.stream()
                .filter(t -> t.status() == status)
                .limit(TOPICS_IN_SUMMARY)
                .map(TopicSummary::topic)
                .toList();
    }
}
