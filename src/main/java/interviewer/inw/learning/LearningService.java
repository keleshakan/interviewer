package interviewer.inw.learning;

import interviewer.inw.assessment.GeneratedAssessment;
import interviewer.inw.assessment.Seniority;
import interviewer.inw.learning.LearningOverview.TopicStatus;
import interviewer.inw.learning.LearningOverview.TopicSummary;
import interviewer.inw.user.UnknownUserException;
import interviewer.inw.user.User;
import interviewer.inw.user.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

@Service
public class LearningService {

    private static final int STRONG_PERCENT = 80;
    private static final int PRACTICE_PERCENT = 50;
    private static final int TOPICS_IN_SUMMARY = 3;

    private final AssessmentResultRepository resultRepository;
    private final QuestionAttemptRepository attemptRepository;
    private final UserRepository userRepository;
    private final Clock clock;
    private final JsonMapper json = JsonMapper.builder().build();

    public LearningService(AssessmentResultRepository resultRepository, QuestionAttemptRepository attemptRepository,
                           UserRepository userRepository, Clock clock) {
        this.resultRepository = resultRepository;
        this.attemptRepository = attemptRepository;
        this.userRepository = userRepository;
        this.clock = clock;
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
                    optionText(q, g.answer()), q.options().get(q.correctOptionIndex()), g.correct(), q.explanation()));
        }
        result.addEvaluation(evaluation(AnswerType.CODE_REVIEW, codeReviewAnswer, codeReview));
        result.addEvaluation(evaluation(AnswerType.DESIGN, designAnswer, design));
        return resultRepository.save(result).getId();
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
