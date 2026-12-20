package interviewer.inw.bank;

import interviewer.inw.assessment.AssessmentPart;
import interviewer.inw.bank.BankAssembler.Selection;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** The selection rules, without a database. */
class BankAssemblerTest {

    private static final List<String> TOPICS = List.of("T0", "T1", "T2", "T3", "T4", "T5", "T6", "T7", "T8", "T9", "T10");
    private static final List<String> STORY_KINDS = List.of("cause", "next", "outcome", "design", "estimate");
    private static final List<String> CODE_KINDS = List.of("output", "value", "compile", "bug", "fix");
    private static final List<String> CONCEPT_KINDS = List.of("define", "compare", "choose", "limits", "why");
    private static final List<String> PATTERNS = List.of("Stack", "Two pointers", "Hash map", "Sliding window");

    private long nextId = 1;

    private McRef mc(String group, String kind, String topic, int used) {
        boolean wrong = "bug".equals(kind) || "fix".equals(kind) || "cause".equals(kind);
        return new McRef(nextId++, group, kind, wrong, topic, used);
    }

    private CodingRef coding(String pattern, int used) {
        return new CodingRef(nextId++, pattern, used);
    }

    /** A bank with {@code perGroup} random questions per group and four coding patterns. */
    private List<McRef> randomBank(int story, int code, int concept, long seed) {
        Random random = new Random(seed);
        List<McRef> bank = new ArrayList<>();
        for (int i = 0; i < story; i++) {
            bank.add(mc("story", STORY_KINDS.get(random.nextInt(5)), TOPICS.get(random.nextInt(11)), random.nextInt(4)));
        }
        for (int i = 0; i < code; i++) {
            bank.add(mc("code", CODE_KINDS.get(random.nextInt(5)), TOPICS.get(random.nextInt(11)), random.nextInt(4)));
        }
        for (int i = 0; i < concept; i++) {
            bank.add(mc("concept", CONCEPT_KINDS.get(random.nextInt(5)), TOPICS.get(random.nextInt(11)),
                    random.nextInt(4)));
        }
        return bank;
    }

    private List<CodingRef> codingBank(int count) {
        List<CodingRef> bank = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            bank.add(coding(PATTERNS.get(i % PATTERNS.size()), i % 3));
        }
        return bank;
    }

    /** The smallest bank that works: exactly the twelve questions, ten different topics, kinds all different. */
    private List<McRef> minimalBank() {
        List<McRef> bank = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            bank.add(mc("story", STORY_KINDS.get(i), TOPICS.get(i), 0));
        }
        for (int i = 0; i < 3; i++) {
            bank.add(mc("code", CODE_KINDS.get(i), TOPICS.get(3 + i), 0));
        }
        for (int i = 0; i < 4; i++) {
            bank.add(mc("concept", CONCEPT_KINDS.get(i), TOPICS.get(6 + i), 0));
        }
        return bank;
    }

    private static Optional<Selection> select(List<McRef> mc, List<CodingRef> coding, Set<Long> servedMc,
                                              Set<Long> servedCoding, int maxSeen, long seed) {
        return BankAssembler.select(mc, coding, servedMc, servedCoding, maxSeen, new Random(seed));
    }

    private static void assertRules(Selection selection, List<McRef> mc, List<CodingRef> coding) {
        Map<Long, McRef> byId = mc.stream().collect(Collectors.toMap(McRef::id, Function.identity()));
        assertThat(selection.story()).hasSize(3);
        assertThat(selection.code()).hasSize(3);
        assertThat(selection.concept()).hasSize(4);
        assertThat(selection.coding()).hasSize(2);
        Set<String> topics = new HashSet<>();
        for (Map.Entry<String, List<Long>> group : Map.of("story", selection.story(), "code", selection.code(),
                "concept", selection.concept()).entrySet()) {
            List<McRef> questions = group.getValue().stream().map(byId::get).toList();
            assertThat(questions).extracting(McRef::group).containsOnly(group.getKey());
            assertThat(questions).extracting(McRef::kind).doesNotHaveDuplicates();
            assertThat(questions.stream().filter(McRef::asksWhatIsWrong).count()).isLessThanOrEqualTo(1);
            questions.forEach(q -> topics.add(q.topic()));
        }
        assertThat(topics).hasSize(10);
        Map<Long, CodingRef> codingById = coding.stream().collect(Collectors.toMap(CodingRef::id, Function.identity()));
        assertThat(selection.coding().stream().map(codingById::get).map(CodingRef::pattern)).doesNotHaveDuplicates();
    }

    @Test
    void aCompleteBankGivesTheRequiredShape() {
        List<McRef> mc = randomBank(12, 12, 12, 1);
        List<CodingRef> coding = codingBank(6);

        Selection selection = select(mc, coding, Set.of(), Set.of(), 3, 7).orElseThrow();

        assertRules(selection, mc, coding);
        assertThat(selection.seen()).isZero();
    }

    @Test
    void fiveHundredRandomCandidatesPerGroupStayWithinTheStepBudget() {
        for (long seed = 0; seed < 5; seed++) {
            List<McRef> mc = randomBank(500, 500, 500, seed);
            List<CodingRef> coding = codingBank(500);

            Selection selection = select(mc, coding, Set.of(), Set.of(), 3, seed).orElseThrow();

            assertRules(selection, mc, coding);
        }
    }

    @Test
    void aBankWithOnlyNineTopicsGivesNothing() {
        List<McRef> mc = new ArrayList<>(minimalBank());
        mc.replaceAll(q -> q.topic().equals("T9") ? new McRef(q.id(), q.group(), q.kind(), q.asksWhatIsWrong(), "T0",
                q.timesUsed()) : q);

        assertThat(select(mc, codingBank(2), Set.of(), Set.of(), 3, 1)).isEmpty();
    }

    @Test
    void aGroupWithTooFewDifferentKindsGivesNothing() {
        List<McRef> mc = new ArrayList<>(minimalBank());
        mc.removeIf(q -> q.group().equals("concept") && q.kind().equals("limits"));
        mc.add(mc("concept", "define", "T9", 0));

        assertThat(select(mc, codingBank(2), Set.of(), Set.of(), 3, 1)).isEmpty();
    }

    @Test
    void aCodeGroupOfOnlyWhatIsWrongKindsGivesNothing() {
        List<McRef> mc = new ArrayList<>(minimalBank());
        mc.removeIf(q -> q.group().equals("code"));
        mc.add(mc("code", "bug", "T3", 0));
        mc.add(mc("code", "fix", "T4", 0));
        mc.add(mc("code", "bug", "T5", 0));

        assertThat(select(mc, codingBank(2), Set.of(), Set.of(), 3, 1)).isEmpty();
    }

    @Test
    void atMostOneWhatIsWrongQuestionIsChosenPerGroup() {
        List<McRef> mc = new ArrayList<>(minimalBank());
        mc.removeIf(q -> q.group().equals("code"));
        mc.add(mc("code", "bug", "T3", 0));
        mc.add(mc("code", "fix", "T4", 0));
        mc.add(mc("code", "output", "T5", 0));
        mc.add(mc("code", "value", "T10", 0));

        List<CodingRef> coding = codingBank(2);

        Selection selection = select(mc, coding, Set.of(), Set.of(), 3, 1).orElseThrow();

        assertRules(selection, mc, coding);
    }

    @Test
    void twoCodingQuestionsNeedDifferentPatterns() {
        List<CodingRef> samePattern = List.of(coding("Stack", 0), coding("Stack", 0), coding("Stack", 0));

        assertThat(select(minimalBank(), samePattern, Set.of(), Set.of(), 3, 1)).isEmpty();
    }

    @Test
    void tooFewQuestionsGiveNothing() {
        assertThat(select(minimalBank().subList(0, 9), codingBank(2), Set.of(), Set.of(), 3, 1)).isEmpty();
        assertThat(select(minimalBank(), codingBank(1), Set.of(), Set.of(), 3, 1)).isEmpty();
    }

    @Test
    void unseenQuestionsArePreferred() {
        List<McRef> mc = randomBank(40, 40, 40, 3);
        List<CodingRef> coding = codingBank(8);
        // Every other question was served, but there are plenty of unseen ones.
        Set<Long> servedMc = mc.stream().map(McRef::id).filter(id -> id % 2 == 0).collect(Collectors.toSet());
        Set<Long> servedCoding = coding.stream().map(CodingRef::id).filter(id -> id % 2 == 0)
                .collect(Collectors.toSet());

        Selection selection = select(mc, coding, servedMc, servedCoding, 3, 5).orElseThrow();

        assertRules(selection, mc, coding);
        assertThat(selection.seen()).isZero();
        Stream.of(selection.story(), selection.code(), selection.concept(), selection.coding())
                .flatMap(List::stream).forEach(id -> assertThat(id % 2).isEqualTo(1));
    }

    @Test
    void servedQuestionsAreUsedWhenNeededUpToMaxSeenAndCounted() {
        List<McRef> mc = minimalBank();
        List<CodingRef> coding = codingBank(2);
        Set<Long> three = Set.of(mc.get(0).id(), mc.get(4).id(), mc.get(8).id());
        Set<Long> four = Set.of(mc.get(0).id(), mc.get(4).id(), mc.get(8).id(), mc.get(9).id());

        Selection withThree = select(mc, coding, three, Set.of(), 3, 1).orElseThrow();

        assertThat(withThree.seen()).isEqualTo(3);
        assertThat(select(mc, coding, four, Set.of(), 3, 1)).as("four repeats are too many").isEmpty();
        assertThat(select(mc, coding, four, Set.of(), 4, 1).orElseThrow().seen()).isEqualTo(4);
        Selection codingSeen = select(mc, coding, Set.of(), Set.of(coding.get(0).id()), 3, 1).orElseThrow();
        assertThat(codingSeen.seen()).isEqualTo(1);
    }

    @Test
    void maxSeenZeroRejectsAnyServedQuestion() {
        List<McRef> mc = minimalBank();

        assertThat(select(mc, codingBank(2), Set.of(mc.get(0).id()), Set.of(), 0, 1)).isEmpty();
        assertThat(select(mc, codingBank(2), Set.of(), Set.of(), 0, 1)).isPresent();
    }

    @Test
    void theLeastUsedQuestionsAreChosenOverMoreUsedOnes() {
        List<McRef> mc = new ArrayList<>();
        Set<Long> fresh = new HashSet<>();
        int topic = 0;
        for (Map.Entry<String, List<String>> group : Map.of("story", STORY_KINDS, "code", CODE_KINDS, "concept",
                CONCEPT_KINDS).entrySet()) {
            int count = group.getKey().equals("concept") ? 4 : 3;
            for (int i = 0; i < count; i++) {
                McRef unused = mc(group.getKey(), group.getValue().get(i), TOPICS.get(topic++), 0);
                fresh.add(unused.id());
                mc.add(unused);
                // A tempting alternative with another kind, the same topic and more uses.
                mc.add(mc(group.getKey(), group.getValue().get(4), TOPICS.get(10), 5));
            }
        }
        List<CodingRef> coding = List.of(coding("Stack", 5), coding("Hash map", 0), coding("Two pointers", 0),
                coding("Sliding window", 5));

        Selection selection = select(mc, coding, Set.of(), Set.of(), 3, 9).orElseThrow();

        Stream.of(selection.story(), selection.code(), selection.concept()).flatMap(List::stream)
                .forEach(id -> assertThat(fresh).contains(id));
        assertThat(selection.coding()).containsExactlyInAnyOrder(coding.get(1).id(), coding.get(2).id());
    }

    @Test
    void aSeedGivesAFixedResultAndAnotherSeedAnother() {
        List<McRef> mc = randomBank(40, 40, 40, 11);
        List<CodingRef> coding = codingBank(8);

        Selection first = select(mc, coding, Set.of(), Set.of(), 3, 42).orElseThrow();
        Selection again = select(mc, coding, Set.of(), Set.of(), 3, 42).orElseThrow();
        Set<Selection> others = new HashSet<>();
        for (long seed = 100; seed < 106; seed++) {
            others.add(select(mc, coding, Set.of(), Set.of(), 3, seed).orElseThrow());
        }

        assertThat(again).isEqualTo(first);
        assertThat(others).hasSizeGreaterThan(1);
    }

    // --- only some groups wanted ---

    private static Optional<Selection> selectGroups(List<McRef> mc, List<CodingRef> coding, int maxSeen, long seed,
                                                    AssessmentPart... wanted) {
        return BankAssembler.select(mc, coding, Set.of(), Set.of(), maxSeen, Set.of(wanted), new Random(seed));
    }

    @Test
    void aBankWithOnlyStoryAndCodingMaterialSuppliesThoseGroups() {
        List<McRef> mc = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            mc.add(mc("story", STORY_KINDS.get(i), TOPICS.get(i), 0));
        }

        assertThat(select(mc, codingBank(2), Set.of(), Set.of(), 3, 1)).as("the whole assessment").isEmpty();
        Selection selection = selectGroups(mc, codingBank(2), 3, 1, AssessmentPart.STORY, AssessmentPart.CODING)
                .orElseThrow();

        assertThat(selection.story()).hasSize(3);
        assertThat(selection.coding()).hasSize(2);
        assertThat(selection.code()).isEmpty();
        assertThat(selection.concept()).isEmpty();
        assertThat(selectGroups(mc, codingBank(2), 3, 1, AssessmentPart.CODE)).isEmpty();
    }

    @Test
    void aSingleGroupCanBeSelectedAlone() {
        List<McRef> mc = minimalBank();

        Selection coding = selectGroups(List.of(), codingBank(3), 3, 1, AssessmentPart.CODING).orElseThrow();
        assertThat(coding.coding()).hasSize(2);
        assertThat(coding.story()).isEmpty();

        Selection concept = selectGroups(mc, List.of(), 3, 1, AssessmentPart.CONCEPT).orElseThrow();
        assertThat(concept.concept()).hasSize(4);
        assertThat(concept.coding()).isEmpty();
        assertThat(selectGroups(mc, List.of(), 3, 1, AssessmentPart.CODING)).isEmpty();
    }

    @Test
    void topicsOfOneChosenGroupAreNotUsedByTheOthers() {
        for (long seed = 0; seed < 50; seed++) {
            List<McRef> mc = randomBank(15, 15, 15, seed);
            Optional<Selection> found = selectGroups(mc, List.of(), 3, seed, AssessmentPart.STORY,
                    AssessmentPart.CODE, AssessmentPart.CONCEPT);
            if (found.isEmpty()) {
                continue;
            }
            Map<Long, McRef> byId = mc.stream().collect(Collectors.toMap(McRef::id, Function.identity()));
            List<String> topics = Stream.of(found.get().story(), found.get().code(), found.get().concept())
                    .flatMap(List::stream).map(id -> byId.get(id).topic()).toList();
            assertThat(topics).hasSize(10).doesNotHaveDuplicates();
        }
    }

    @Test
    void overlappingTopicsBetweenTwoGroupsAreResolvedOrRefused() {
        // Stories use T0-T2 and the concepts T0-T4: only five topics exist, so seven different ones are
        // impossible for both groups together although each group alone is fine.
        List<McRef> mc = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            mc.add(mc("story", STORY_KINDS.get(i), TOPICS.get(i), 0));
        }
        for (int i = 0; i < 5; i++) {
            mc.add(mc("concept", CONCEPT_KINDS.get(i), TOPICS.get(i), 0));
        }

        assertThat(selectGroups(mc, List.of(), 3, 1, AssessmentPart.CONCEPT)).isPresent();
        assertThat(selectGroups(mc, List.of(), 3, 1, AssessmentPart.STORY, AssessmentPart.CONCEPT)).isEmpty();
    }

    @Test
    void theSeenBudgetCoversOnlyTheWantedGroups() {
        List<McRef> mc = minimalBank();
        Set<Long> servedStories = mc.stream().filter(q -> q.group().equals("story")).map(McRef::id)
                .collect(Collectors.toSet());

        Optional<Selection> concept = BankAssembler.select(mc, List.of(), servedStories, Set.of(), 0,
                Set.of(AssessmentPart.CONCEPT), new Random(1));
        Optional<Selection> story = BankAssembler.select(mc, List.of(), servedStories, Set.of(), 0,
                Set.of(AssessmentPart.STORY), new Random(1));

        assertThat(concept).isPresent();
        assertThat(story).as("all three stories were served and no repeat is allowed").isEmpty();
    }
}
