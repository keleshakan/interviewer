package interviewer.inw.learning;

import interviewer.inw.assessment.GeneratedAssessment;
import interviewer.inw.assessment.Seniority;
import interviewer.inw.learning.LearningOverview.TopicStatus;
import interviewer.inw.learning.LearningOverview.TopicSummary;
import interviewer.inw.user.User;
import interviewer.inw.user.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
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
    private final JsonMapper json = JsonMapper.builder().build();

    public LearningService(AssessmentResultRepository resultRepository, QuestionAttemptRepository attemptRepository,
                           UserRepository userRepository) {
        this.resultRepository = resultRepository;
        this.attemptRepository = attemptRepository;
        this.userRepository = userRepository;
    }

    /**
     * Saves a submitted assessment: the graded multiple-choice questions and the two coding answers as PENDING
     * evaluations for background grading.
     *
     * @param codingAnswers the answers to the coding questions, in order
     * @param codingQuestions the same questions, in the same order: their problem text and reference solution are
     *                        kept for the solution panel, never the harness or tests. A missing one leaves null columns.
     * @param timeUsed seconds spent in each section
     * @param focusLoss how often and how long the candidate left the page
     * @return the id of the saved result
     */
    @Transactional
    public Long record(String username, Seniority seniority, List<GradedQuestion> graded,
                       List<String> codingAnswers, List<GeneratedAssessment.CodingQuestion> codingQuestions,
                       SectionSeconds timeUsed, FocusLoss focusLoss) {
        User user = findUser(username);
        int correct = (int) graded.stream().filter(GradedQuestion::correct).count();
        AssessmentResult result = new AssessmentResult(user, seniority, correct, graded.size(), Instant.now());
        result.setTimeUsed(timeUsed);
        result.setFocusLoss(focusLoss);
        for (int i = 0; i < graded.size(); i++) {
            GradedQuestion g = graded.get(i);
            GeneratedAssessment.MultipleChoiceQuestion q = g.question();
            result.addAttempt(new QuestionAttempt(i + 1, q.topic(), q.scenario(), q.code(), q.question(),
                    optionText(q, g.answer()), q.options().get(q.correctOptionIndex()), g.correct(), q.explanation()));
        }
        for (int i = 0; i < codingAnswers.size(); i++) {
            AnswerEvaluation evaluation = new AnswerEvaluation(AssessmentPoints.codingType(i), codingAnswers.get(i));
            if (i < codingQuestions.size() && codingQuestions.get(i) != null) {
                snapshot(evaluation, codingQuestions.get(i));
            }
            result.addEvaluation(evaluation);
        }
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

    private void snapshot(AnswerEvaluation evaluation, GeneratedAssessment.CodingQuestion q) {
        ProblemSnapshot problem = new ProblemSnapshot(q.title(), q.difficulty(), q.description(),
                q.examples() == null ? List.of() : q.examples(), q.constraints());
        evaluation.attachSolution(json.writeValueAsString(problem), q.referenceSolution(),
                q.testCases() != null && !q.testCases().isEmpty());
    }

    /** The public part of a coding question. A separate record, so the harness and tests cannot be added by mistake. */
    private record ProblemSnapshot(String title, String difficulty, String description,
                                   List<GeneratedAssessment.Example> examples, String constraints) {
    }

    private User findUser(String username) {
        return userRepository.findByUsername(username)
                .orElseThrow(() -> new IllegalStateException("Unknown user: " + username));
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
