package interviewer.inw.learning;

import interviewer.inw.assessment.Seniority;
import interviewer.inw.learning.TrendsView.AssessmentPoint;
import interviewer.inw.learning.TrendsView.Direction;
import interviewer.inw.learning.TrendsView.SeriesPoint;
import interviewer.inw.learning.TrendsView.TopicTrend;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Builds the progress page from plain rows, so nothing here needs a database and the queries can select only the
 * columns they need (no answer or feedback text). The points use the same rules as {@link AssessmentPoints}.
 */
final class Trends {

    static final int MAX_ASSESSMENTS = 30;
    /** Attempts needed before a topic gets a trend: with fewer, one lucky assessment decides it. */
    static final int MIN_ATTEMPTS_FOR_TREND = 8;
    static final int RECENT_ATTEMPTS = 5;
    /** Percentage points between recent and earlier accuracy that count as a real change. */
    static final int TREND_POINTS = 15;

    private Trends() {
    }

    /** One saved result, without its questions and answers. */
    record ResultRow(Long id, Instant completedAt, Seniority level, int correctCount, int totalCount,
                     Integer multipleChoiceSeconds, Integer codeReviewSeconds, Integer designSeconds) {
    }

    /** The grade of one answer: no answer text, no feedback. */
    record EvaluationRow(Long resultId, AnswerType type, GradingStatus status, Integer score) {
    }

    record AttemptRow(Long resultId, String topic, boolean correct) {
    }

    static TrendsView build(List<ResultRow> resultRows, List<EvaluationRow> evaluationRows,
                            List<AttemptRow> attemptRows) {
        List<ResultRow> results = resultRows.stream()
                .sorted(Comparator.comparing(ResultRow::completedAt).thenComparing(ResultRow::id))
                .toList();
        Map<Long, List<EvaluationRow>> evaluationsByResult = evaluationRows.stream()
                .collect(Collectors.groupingBy(EvaluationRow::resultId));

        List<AssessmentPoint> points = results.stream()
                .skip(Math.max(0, results.size() - MAX_ASSESSMENTS))
                .map(row -> point(row, evaluationsByResult.getOrDefault(row.id(), List.of())))
                .toList();

        Map<Long, Integer> order = new HashMap<>();
        for (ResultRow row : results) {
            order.put(row.id(), order.size());
        }
        List<AttemptRow> chronological = attemptRows.stream()
                .filter(a -> order.containsKey(a.resultId()))
                .sorted(Comparator.comparing(a -> order.get(a.resultId()))) // stable: keeps the question order
                .toList();
        return new TrendsView(points, average(points), topics(chronological));
    }

    private static AssessmentPoint point(ResultRow row, List<EvaluationRow> evaluationRows) {
        // Rebuilt without text, so AssessmentPoints decides the weights of each generation in one place only.
        AssessmentResult result = new AssessmentResult(null, row.level(), row.correctCount(), row.totalCount(),
                row.completedAt());
        for (EvaluationRow e : evaluationRows) {
            AnswerEvaluation evaluation = new AnswerEvaluation(e.type(), "");
            if (e.status() == GradingStatus.DONE && e.score() != null) {
                evaluation.complete(e.score(), null, null);
            } else if (e.status() == GradingStatus.FAILED) {
                evaluation.fail(null);
            }
            result.addEvaluation(evaluation);
        }
        Map<AnswerType, AnswerEvaluation> byType = result.getEvaluations().stream()
                .collect(Collectors.toMap(AnswerEvaluation::getType, Function.identity(), (a, b) -> a));
        return new AssessmentPoint(row.id(), row.completedAt(), row.level().name(), row.correctCount(),
                row.totalCount(), row.correctCount() * AssessmentPoints.perQuestion(result),
                answer(result, byType.get(AnswerType.CODE_REVIEW)), answer(result, byType.get(AnswerType.DESIGN)),
                AssessmentPoints.total(result),
                new SectionSeconds(row.multipleChoiceSeconds(), row.codeReviewSeconds(), row.designSeconds()));
    }

    private static Integer answer(AssessmentResult result, AnswerEvaluation evaluation) {
        return evaluation == null ? null : AssessmentPoints.answer(result, evaluation);
    }

    private static SectionSeconds average(List<AssessmentPoint> points) {
        return new SectionSeconds(
                mean(points.stream().map(p -> p.seconds().multipleChoice()).toList()),
                mean(points.stream().map(p -> p.seconds().codeReview()).toList()),
                mean(points.stream().map(p -> p.seconds().design()).toList()));
    }

    private static Integer mean(List<Integer> values) {
        return values.stream().filter(v -> v != null).mapToInt(Integer::intValue).average().stream()
                .mapToObj(avg -> (int) Math.round(avg)).findFirst().orElse(null);
    }

    private static List<TopicTrend> topics(List<AttemptRow> chronological) {
        Map<String, List<AttemptRow>> byTopic = new LinkedHashMap<>();
        for (AttemptRow attempt : chronological) {
            byTopic.computeIfAbsent(attempt.topic(), t -> new ArrayList<>()).add(attempt);
        }
        return byTopic.entrySet().stream()
                .map(entry -> topic(entry.getKey(), entry.getValue()))
                .sorted(Comparator.comparingInt(TopicTrend::accuracy)
                        .thenComparing(Comparator.comparingInt(TopicTrend::attempts).reversed())
                        .thenComparing(TopicTrend::topic))
                .toList();
    }

    private static TopicTrend topic(String topic, List<AttemptRow> attempts) {
        int accuracy = percent(attempts);
        Integer earlier = null;
        Integer recent = null;
        Direction trend = Direction.NONE;
        if (attempts.size() >= MIN_ATTEMPTS_FOR_TREND) {
            int split = attempts.size() - RECENT_ATTEMPTS;
            earlier = percent(attempts.subList(0, split));
            recent = percent(attempts.subList(split, attempts.size()));
            int change = recent - earlier;
            trend = change >= TREND_POINTS ? Direction.UP : change <= -TREND_POINTS ? Direction.DOWN : Direction.FLAT;
        }
        return new TopicTrend(topic, attempts.size(), accuracy, earlier, recent, trend, series(attempts));
    }

    /** The running accuracy after each assessment that had the topic. */
    private static List<SeriesPoint> series(List<AttemptRow> attempts) {
        List<SeriesPoint> series = new ArrayList<>();
        int correct = 0;
        for (int i = 0; i < attempts.size(); i++) {
            AttemptRow attempt = attempts.get(i);
            correct += attempt.correct() ? 1 : 0;
            boolean lastOfAssessment = i == attempts.size() - 1
                    || !attempts.get(i + 1).resultId().equals(attempt.resultId());
            if (lastOfAssessment) {
                series.add(new SeriesPoint(attempt.resultId(), percent(correct, i + 1)));
            }
        }
        return series;
    }

    private static int percent(List<AttemptRow> attempts) {
        return percent((int) attempts.stream().filter(AttemptRow::correct).count(), attempts.size());
    }

    private static int percent(int correct, int total) {
        return (int) Math.round(correct * 100.0 / total);
    }
}
