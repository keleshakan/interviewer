package interviewer.inw.bank;

import interviewer.inw.assessment.GeneratedAssessment;
import interviewer.inw.assessment.Seniority;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Saves checked questions and counts what is saved. A question is dropped when the bank already has it, by exact
 * text or by a near copy of the same level and topic (or pattern).
 *
 * <p>Not transactional as a whole on purpose: every item is saved in its own transaction, because on PostgreSQL one
 * failed insert (for example a duplicate that slipped in between the check and the insert) would otherwise abort the
 * rest of the batch.
 */
@Service
public class QuestionBank {

    /** The fewest hidden tests a coding question needs to be graded reliably. */
    static final int MIN_TESTS = 3;
    static final String SOURCE_BANK_JOB = "BANK_JOB";
    private static final List<String> GROUPS = List.of("story", "code", "concept");
    private static final int WRONG_ANSWERS = 3;

    private static final Logger log = LoggerFactory.getLogger(QuestionBank.class);

    private final BankMultipleChoiceRepository multipleChoice;
    private final BankCodingQuestionRepository coding;
    private final Clock clock;
    private final String model;

    public QuestionBank(BankMultipleChoiceRepository multipleChoice, BankCodingQuestionRepository coding, Clock clock,
                        @Value("${llm.model}") String model) {
        this.multipleChoice = multipleChoice;
        this.coding = coding;
        this.clock = clock;
        this.model = model;
    }

    public SaveResult saveMultipleChoice(Seniority level, List<McItem> items) {
        int saved = 0;
        int duplicates = 0;
        String group = items.isEmpty() ? "?" : String.valueOf(items.get(0).group());
        for (McItem item : items) {
            if (!usable(item)) {
                log.warn("Skipped a multiple-choice question that is incomplete");
                continue;
            }
            String hash = ContentHash.multipleChoice(item.scenario(), item.code(), item.question());
            if (multipleChoice.existsByContentHash(hash) || nearCopy(level, item)) {
                duplicates++;
                continue;
            }
            BankMultipleChoice row = new BankMultipleChoice(level, item.group(), item.kind(),
                    item.asksWhatIsWrong(), item.topic(), item.scenario(), item.code(), item.question(),
                    item.options().get(0), List.copyOf(item.options().subList(1, item.options().size())),
                    item.explanation(), item.verifiedByRun(), hash, SOURCE_BANK_JOB, model, clock.instant());
            try {
                multipleChoice.save(row);
                saved++;
            } catch (DataIntegrityViolationException e) {
                if (multipleChoice.existsByContentHash(hash)) {
                    duplicates++; // another thread saved the same text first
                } else {
                    log.warn("A multiple-choice question could not be saved: {}", e.getClass().getSimpleName());
                }
            }
        }
        log.info("Saved {} of {} multiple-choice questions for {} {}", saved, items.size(), level, group);
        return new SaveResult(saved, duplicates);
    }

    public SaveResult saveCoding(Seniority level, List<CodingItem> items) {
        int saved = 0;
        int duplicates = 0;
        for (CodingItem item : items) {
            if (!usable(item)) {
                log.warn("Skipped a coding question that is incomplete or has fewer than {} tests", MIN_TESTS);
                continue;
            }
            GeneratedAssessment.CodingQuestion question = item.question();
            String hash = ContentHash.coding(question.title(), question.description());
            if (coding.existsByContentHash(hash) || nearCopy(level, item)) {
                duplicates++;
                continue;
            }
            try {
                coding.save(new BankCodingQuestion(level, item.pattern(), question, hash, SOURCE_BANK_JOB, model,
                        clock.instant()));
                saved++;
            } catch (DataIntegrityViolationException e) {
                if (coding.existsByContentHash(hash)) {
                    duplicates++;
                } else {
                    log.warn("A coding question could not be saved: {}", e.getClass().getSimpleName());
                }
            }
        }
        log.info("Saved {} of {} coding questions for {}", saved, items.size(), level);
        return new SaveResult(saved, duplicates);
    }

    private static boolean usable(McItem item) {
        return item != null && present(item.group()) && present(item.kind()) && present(item.topic())
                && present(item.question()) && present(item.explanation())
                && item.options() != null && item.options().size() == 1 + WRONG_ANSWERS
                && item.options().stream().allMatch(QuestionBank::present);
    }

    private static boolean usable(CodingItem item) {
        if (item == null || item.question() == null || !present(item.pattern())) {
            return false;
        }
        GeneratedAssessment.CodingQuestion q = item.question();
        return present(q.title()) && present(q.difficulty()) && present(q.description())
                && present(q.starterCode()) && present(q.harness()) && present(q.referenceSolution())
                && q.parameterNames() != null && q.examples() != null
                && q.testCases() != null && q.testCases().size() >= MIN_TESTS;
    }

    private static boolean present(String text) {
        return text != null && !text.isBlank();
    }

    private boolean nearCopy(Seniority level, McItem item) {
        String text = joined(item.scenario(), item.code(), item.question());
        return multipleChoice.findTop300BySeniorityAndTopicAndRetiredFalseOrderByIdDesc(level, item.topic()).stream()
                .anyMatch(known -> NearDuplicates.similar(text,
                        joined(known.getScenario(), known.getCode(), known.getQuestion())));
    }

    private boolean nearCopy(Seniority level, CodingItem item) {
        String text = joined(item.question().title(), item.question().description());
        return coding.findTop300BySeniorityAndPatternAndRetiredFalseOrderByIdDesc(level, item.pattern()).stream()
                .anyMatch(known -> NearDuplicates.similar(text, joined(known.getTitle(), known.getDescription())));
    }

    private static String joined(String... parts) {
        StringBuilder text = new StringBuilder();
        for (String part : parts) {
            if (part != null) {
                text.append(part).append('\n');
            }
        }
        return text.toString();
    }

    /** Counts for choosing what to generate next, in one pass over the database. */
    @Transactional(readOnly = true)
    public BankCounts counts() {
        Map<Seniority, int[]> perLevel = new EnumMap<>(Seniority.class);
        for (Object[] row : multipleChoice.countByLevelGroupAndTopic()) {
            int[] counts = perLevel.computeIfAbsent((Seniority) row[0], key -> new int[4]);
            int group = GROUPS.indexOf((String) row[1]);
            if (group >= 0) {
                counts[group] += ((Number) row[3]).intValue();
            }
        }
        for (Object[] row : coding.countByLevelAndPattern()) {
            perLevel.computeIfAbsent((Seniority) row[0], key -> new int[4])[3] += ((Number) row[2]).intValue();
        }
        Map<Seniority, BankCounts.Level> levels = new EnumMap<>(Seniority.class);
        for (Seniority level : Seniority.values()) {
            int[] c = perLevel.getOrDefault(level, new int[4]);
            levels.put(level, new BankCounts.Level(c[0], c[1], c[2], c[3]));
        }
        return new BankCounts(levels);
    }

    /** Everything the Settings page shows about the bank; all three levels are always present. */
    @Transactional(readOnly = true)
    public BankStats stats() {
        List<Object[]> mcRows = multipleChoice.countByLevelGroupAndTopic();
        List<Object[]> codingRows = coding.countByLevelAndPattern();
        List<BankStats.LevelStats> levels = new ArrayList<>();
        int totalMc = 0;
        int totalCoding = 0;
        for (Seniority level : Seniority.values()) {
            Map<String, Integer> groups = new LinkedHashMap<>();
            GROUPS.forEach(group -> groups.put(group, 0));
            Map<String, Integer> topics = new LinkedHashMap<>();
            for (Object[] row : mcRows) {
                if (row[0] == level) {
                    int count = ((Number) row[3]).intValue();
                    groups.merge((String) row[1], count, Integer::sum);
                    topics.merge((String) row[2], count, Integer::sum);
                }
            }
            Map<String, Integer> patterns = new LinkedHashMap<>();
            for (Object[] row : codingRows) {
                if (row[0] == level) {
                    patterns.merge((String) row[1], ((Number) row[2]).intValue(), Integer::sum);
                }
            }
            int mc = groups.values().stream().mapToInt(Integer::intValue).sum();
            int codingCount = patterns.values().stream().mapToInt(Integer::intValue).sum();
            totalMc += mc;
            totalCoding += codingCount;
            levels.add(new BankStats.LevelStats(level.value(), level.label(), mc, codingCount, groups,
                    topics.entrySet().stream().map(e -> new BankStats.TopicCount(e.getKey(), e.getValue()))
                            .sorted(Comparator.comparingInt(BankStats.TopicCount::count).reversed()
                                    .thenComparing(BankStats.TopicCount::topic))
                            .toList(),
                    patterns.entrySet().stream().map(e -> new BankStats.PatternCount(e.getKey(), e.getValue()))
                            .sorted(Comparator.comparingInt(BankStats.PatternCount::count).reversed()
                                    .thenComparing(BankStats.PatternCount::pattern))
                            .toList()));
        }
        int retired = (int) (multipleChoice.countByRetiredTrue() + coding.countByRetiredTrue());
        return new BankStats(totalMc + totalCoding, totalMc, totalCoding, retired, levels);
    }
}
