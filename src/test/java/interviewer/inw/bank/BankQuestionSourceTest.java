package interviewer.inw.bank;

import interviewer.inw.assessment.AssessmentPart;
import interviewer.inw.assessment.BankGroups;
import interviewer.inw.assessment.GeneratedAssessment.MultipleChoiceQuestion;
import interviewer.inw.assessment.QuestionRef;
import interviewer.inw.assessment.Seniority;
import interviewer.inw.user.User;
import interviewer.inw.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Serving from a real (in-memory H2) database. Not {@code @Transactional}, because serving writes in its own
 * transactions (and from two threads); the tables are cleared before each test.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:bank-serving-test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect"
})
class BankQuestionSourceTest {

    private static final Instant NOW = Instant.parse("2026-12-20T10:00:00Z");

    @Autowired
    private BankMultipleChoiceRepository mcRepository;
    @Autowired
    private BankServingRepository servingRepository;
    @Autowired
    private UserRepository users;
    @Autowired
    private PlatformTransactionManager transactionManager;

    private int hashes;

    @BeforeEach
    void emptyEverything() {
        servingRepository.deleteAll();
        mcRepository.deleteAll();
        users.deleteAll();
        users.save(new User("alice", "x"));
        users.save(new User("bob", "x"));
    }

    private BankQuestionSource source(int maxSeen, long seed, Instant now) {
        return new BankQuestionSource(mcRepository, servingRepository, users,
                Clock.fixed(now, ZoneOffset.UTC), transactionManager, maxSeen, () -> new Random(seed));
    }

    private BankMultipleChoice mc(String prefix, int n, String kind, boolean wrong, String topic) {
        String group = switch (prefix) {
            case "S" -> "story";
            case "C" -> "code";
            default -> "concept";
        };
        BankMultipleChoice row = new BankMultipleChoice(Seniority.MID, group, kind, wrong, topic,
                "S".equals(prefix) ? "A story." : null, "C".equals(prefix) ? "int x = 1;" : null,
                prefix + n + ": What?", "Right " + prefix + n,
                List.of("Wrong a " + prefix + n, "Wrong b " + prefix + n, "Wrong c " + prefix + n), "Because.", false,
                "hash-" + (hashes++), "BANK_JOB", "model", NOW);
        return mcRepository.save(row);
    }

    /** Exactly the ten multiple-choice questions an assessment needs, for MID. */
    private List<Long> fullBank() {
        List<Long> ids = new ArrayList<>();
        String[] storyKinds = {"cause", "next", "outcome"};
        String[] codeKinds = {"output", "value", "compile"};
        String[] conceptKinds = {"define", "compare", "choose", "limits"};
        for (int i = 0; i < 3; i++) {
            ids.add(mc("S", i, storyKinds[i], i == 0, "Topic " + i).getId());
        }
        for (int i = 0; i < 3; i++) {
            ids.add(mc("C", i, codeKinds[i], false, "Topic " + (3 + i)).getId());
        }
        for (int i = 0; i < 4; i++) {
            ids.add(mc("K", i, conceptKinds[i], false, "Topic " + (6 + i)).getId());
        }
        return ids;
    }

    private static final Set<AssessmentPart> CHOICES =
            Set.of(AssessmentPart.STORY, AssessmentPart.CODE, AssessmentPart.CONCEPT);

    /** All three multiple-choice groups from the bank, the code review and design live. */
    private static Optional<BankGroups> choices(BankQuestionSource source, Seniority level, String username) {
        return source.pickGroups(level, username, (parts, topics) -> parts.equals(CHOICES));
    }

    private static List<MultipleChoiceQuestion> questions(BankGroups groups) {
        return Stream.of(groups.stories(), groups.code(), groups.concepts()).flatMap(List::stream).toList();
    }

    @Test
    void theBankNeverSuppliesAWholeAssessment() {
        fullBank();

        assertThat(source(3, 1, NOW).pickFull(Seniority.MID, "alice")).isEmpty();
    }

    @Test
    void aFullBankGivesAllTenMultipleChoiceQuestionsAndNoOpenQuestion() {
        fullBank();

        BankGroups groups = choices(source(3, 1, NOW), Seniority.MID, "alice").orElseThrow();

        assertThat(groups.stories()).hasSize(3).allSatisfy(q -> assertThat(q.question()).startsWith("S"));
        assertThat(groups.code()).hasSize(3).allSatisfy(q -> assertThat(q.question()).startsWith("C"));
        assertThat(groups.concepts()).hasSize(4).allSatisfy(q -> assertThat(q.question()).startsWith("K"));
        assertThat(groups.codeReview()).isNull();
        assertThat(groups.design()).isNull();
        assertThat(groups.refs()).hasSize(10).allSatisfy(ref -> assertThat(ref.type()).isEqualTo("MC"));
        assertThat(groups.seen()).isZero();
        assertThat(questions(groups)).extracting(MultipleChoiceQuestion::topic).doesNotHaveDuplicates();
    }

    @Test
    void optionsArePermutationsOfTheStoredAnswersAndTheCorrectIndexFollowsThem() {
        fullBank();

        List<MultipleChoiceQuestion> first = questions(choices(source(3, 1, NOW), Seniority.MID, "alice")
                .orElseThrow());
        List<MultipleChoiceQuestion> second = questions(choices(source(3, 2, NOW), Seniority.MID, "alice")
                .orElseThrow());

        for (MultipleChoiceQuestion q : first) {
            String id = q.question().substring(0, q.question().indexOf(':'));
            assertThat(q.options()).containsExactlyInAnyOrder("Right " + id, "Wrong a " + id, "Wrong b " + id,
                    "Wrong c " + id);
            assertThat(q.options().get(q.correctOptionIndex())).isEqualTo("Right " + id);
            assertThat(q.explanation()).isEqualTo("Because.");
        }
        assertThat(first.stream().map(MultipleChoiceQuestion::options).toList())
                .isNotEqualTo(second.stream().map(MultipleChoiceQuestion::options).toList());
        for (MultipleChoiceQuestion q : second) {
            assertThat(q.options().get(q.correctOptionIndex())).startsWith("Right");
        }
    }

    @Test
    void theMappingShufflesWithTheGivenRandomAndKeepsTheText() {
        BankMultipleChoice row = mc("C", 0, "output", false, "Topic 0");

        MultipleChoiceQuestion a = BankQuestionSource.toMultipleChoice(row, new Random(5));
        MultipleChoiceQuestion b = BankQuestionSource.toMultipleChoice(row, new Random(5));

        assertThat(a).isEqualTo(b);
        assertThat(a.code()).isEqualTo("int x = 1;");
        assertThat(a.scenario()).isNull();
        assertThat(a.question()).isEqualTo("C0: What?");
        assertThat(a.options().get(a.correctOptionIndex())).isEqualTo("Right C0");
    }

    @Test
    void aRetiredQuestionIsNeverChosen() {
        List<Long> ids = fullBank();
        BankMultipleChoice spare = mc("K", 9, "why", false, "Topic 10");
        BankMultipleChoice retired = mcRepository.findById(ids.get(9)).orElseThrow();
        retired.setRetired(true);
        mcRepository.save(retired);

        for (long seed = 0; seed < 5; seed++) {
            BankGroups pick = choices(source(3, seed, NOW), Seniority.MID, "alice").orElseThrow();
            assertThat(pick.refs()).doesNotContain(new QuestionRef("MC", retired.getId()));
            assertThat(pick.refs()).contains(new QuestionRef("MC", spare.getId()));
        }
        spare.setRetired(true);
        mcRepository.save(spare);
        assertThat(choices(source(3, 1, NOW), Seniority.MID, "alice")).isEmpty();
    }

    @Test
    void otherLevelsAnUnknownUserAndAnEmptyBankGiveNothing() {
        assertThat(choices(source(3, 1, NOW), Seniority.MID, "alice")).as("empty bank").isEmpty();
        fullBank();

        assertThat(choices(source(3, 1, NOW), Seniority.MID, "nobody")).isEmpty();
        assertThat(choices(source(3, 1, NOW), Seniority.MID, null)).isEmpty();
        assertThat(choices(source(3, 1, NOW), Seniority.SENIOR, "alice")).isEmpty();
    }

    @Test
    void markingServedWritesServingsAndCountsUseOnce() {
        fullBank();
        Instant later = NOW.plusSeconds(3600);
        BankGroups pick = choices(source(3, 1, NOW), Seniority.MID, "alice").orElseThrow();

        source(3, 1, later).markServed("alice", pick.refs());

        User alice = users.findByUsername("alice").orElseThrow();
        assertThat(servingRepository.servedIds(alice.getId(), "MC")).hasSize(10);
        assertThat(servingRepository.servedIds(users.findByUsername("bob").orElseThrow().getId(), "MC")).isEmpty();
        assertThat(servingRepository.findAll()).hasSize(10)
                .allSatisfy(serving -> {
                    assertThat(serving.getTimesServed()).isEqualTo(1);
                    assertThat(serving.getFirstServedAt()).isEqualTo(later);
                    assertThat(serving.getLastServedAt()).isEqualTo(later);
                });
        assertThat(mcRepository.findAll()).allSatisfy(row -> {
            assertThat(row.getTimesUsed()).isEqualTo(1);
            assertThat(row.getLastUsedAt()).isEqualTo(later);
        });
    }

    @Test
    void servingTheSameQuestionsAgainUpdatesTheRowInsteadOfAddingOne() {
        fullBank();
        BankGroups pick = choices(source(3, 1, NOW), Seniority.MID, "alice").orElseThrow();
        Instant later = NOW.plusSeconds(60);

        source(3, 1, NOW).markServed("alice", pick.refs());
        source(3, 1, later).markServed("alice", pick.refs());

        assertThat(servingRepository.findAll()).hasSize(10).allSatisfy(serving -> {
            assertThat(serving.getTimesServed()).isEqualTo(2);
            assertThat(serving.getFirstServedAt()).isEqualTo(NOW);
            assertThat(serving.getLastServedAt()).isEqualTo(later);
        });
        assertThat(mcRepository.findAll()).allSatisfy(row -> assertThat(row.getTimesUsed()).isEqualTo(2));
    }

    @Test
    void whatOneUserWasServedIsStillNewToAnother() {
        fullBank();
        BankGroups pick = choices(source(3, 1, NOW), Seniority.MID, "alice").orElseThrow();
        source(0, 1, NOW).markServed("alice", pick.refs());

        assertThat(choices(source(0, 1, NOW), Seniority.MID, "alice")).as("all ten are repeats").isEmpty();
        BankGroups forBob = choices(source(0, 1, NOW), Seniority.MID, "bob").orElseThrow();
        assertThat(forBob.seen()).isZero();
        assertThat(forBob.refs()).containsExactlyInAnyOrderElementsOf(pick.refs());
    }

    @Test
    void repeatsUpToMaxSeenAreAllowedAndCounted() {
        fullBank();
        BankGroups pick = choices(source(3, 1, NOW), Seniority.MID, "alice").orElseThrow();
        List<QuestionRef> three = pick.refs().subList(0, 3);
        source(3, 1, NOW).markServed("alice", three);

        assertThat(choices(source(3, 1, NOW), Seniority.MID, "alice").orElseThrow().seen()).isEqualTo(3);
        assertThat(choices(source(2, 1, NOW), Seniority.MID, "alice")).isEmpty();
    }

    @Test
    void twoRequestsMarkingTheSameQuestionsAtOnceLeaveOneRowEach() throws Exception {
        fullBank();
        BankGroups pick = choices(source(3, 1, NOW), Seniority.MID, "alice").orElseThrow();
        BankQuestionSource source = source(3, 1, NOW);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch go = new CountDownLatch(1);
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                futures.add(pool.submit(() -> {
                    go.await();
                    source.markServed("alice", pick.refs());
                    return null;
                }));
            }
            go.countDown();
            for (Future<?> future : futures) {
                future.get(20, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        List<BankServing> rows = servingRepository.findAll();
        assertThat(rows).hasSize(10);
        assertThat(rows.stream().map(serving -> serving.getQuestionType() + serving.getQuestionId()).distinct())
                .hasSize(10);
        assertThat(mcRepository.findAll()).allSatisfy(row -> assertThat(row.getTimesUsed()).isEqualTo(2));
        assertThat(Collections.max(rows.stream().map(BankServing::getTimesServed).toList())).isLessThanOrEqualTo(2);
    }

    @Test
    void markingNothingOrAnUnknownUserChangesNothing() {
        fullBank();

        source(3, 1, NOW).markServed("alice", List.of());
        source(3, 1, NOW).markServed("nobody", List.of(new QuestionRef("MC", 1)));
        source(3, 1, NOW).markServed(null, List.of(new QuestionRef("MC", 1)));

        assertThat(servingRepository.findAll()).isEmpty();
        assertThat(mcRepository.findAll()).allSatisfy(row -> assertThat(row.getTimesUsed()).isZero());
    }

    // --- some whole groups (hybrid assessments) ---

    @Test
    void groupsThatTheBankCanFillAreReturnedWholeAndTheRestIsLeftEmpty() {
        for (int i = 0; i < 3; i++) {
            mc("S", i, new String[] {"cause", "next", "outcome"}[i], i == 0, "Topic " + i);
        }
        List<Set<AssessmentPart>> asked = new ArrayList<>();
        List<Set<String>> reserved = new ArrayList<>();

        BankGroups groups = source(3, 1, NOW).pickGroups(Seniority.MID, "alice", (parts, topics) -> {
            asked.add(parts);
            reserved.add(topics);
            return true;
        }).orElseThrow();

        assertThat(groups.parts()).containsExactly(AssessmentPart.STORY);
        assertThat(groups.stories()).hasSize(3);
        assertThat(groups.code()).isEmpty();
        assertThat(groups.concepts()).isEmpty();
        assertThat(groups.refs()).hasSize(3);
        assertThat(groups.topics()).containsExactlyInAnyOrder("Topic 0", "Topic 1", "Topic 2");
        // The only set asked about is the one that worked, and with the topics it reserves.
        assertThat(asked).hasSize(1);
        assertThat(reserved.getFirst()).containsExactlyInAnyOrder("Topic 0", "Topic 1", "Topic 2");
        assertThat(groups.stories()).allSatisfy(q -> assertThat(q.options()).hasSize(4));
    }

    @Test
    void aSetThatTheLiveRemainderCannotBePlannedAroundIsSkipped() {
        fullBank();
        List<Set<AssessmentPart>> asked = new ArrayList<>();

        BankGroups groups = source(3, 1, NOW).pickGroups(Seniority.MID, "alice", (parts, topics) -> {
            asked.add(parts);
            return parts.size() <= 2;
        }).orElseThrow();

        assertThat(groups.parts()).containsExactlyInAnyOrder(AssessmentPart.STORY, AssessmentPart.CODE);
        // Only multiple-choice groups come from the bank, the biggest sets first.
        assertThat(asked).allSatisfy(parts -> assertThat(parts).doesNotContain(AssessmentPart.REVIEW,
                AssessmentPart.DESIGN));
        assertThat(asked.getFirst()).isEqualTo(CHOICES);
        assertThat(groups.refs()).hasSize(6);
    }

    @Test
    void noGroupsWhenNothingFitsTheUserIsUnknownOrTheBankIsEmpty() {
        assertThat(source(3, 1, NOW).pickGroups(Seniority.MID, "alice", (p, t) -> true)).as("empty bank").isEmpty();
        fullBank();

        assertThat(source(3, 1, NOW).pickGroups(Seniority.MID, "alice", (p, t) -> false)).isEmpty();
        assertThat(source(3, 1, NOW).pickGroups(Seniority.MID, "nobody", (p, t) -> true)).isEmpty();
        assertThat(source(3, 1, NOW).pickGroups(Seniority.MID, null, (p, t) -> true)).isEmpty();
        assertThat(source(3, 1, NOW).pickGroups(Seniority.SENIOR, "alice", (p, t) -> true)).isEmpty();
    }

    @Test
    void pickingGroupsRecordsNothingAsServed() {
        fullBank();

        source(3, 1, NOW).pickGroups(Seniority.MID, "alice", (p, t) -> true).orElseThrow();

        assertThat(servingRepository.count()).isZero();
    }

    @Test
    void servedQuestionsOfAGroupAreOnlyRepeatedWithinTheSeenLimit() {
        fullBank();
        BankGroups pick = choices(source(3, 1, NOW), Seniority.MID, "alice").orElseThrow();
        source(3, 1, NOW).markServed("alice", pick.refs());

        // Every question was served and no repeat is allowed: no group can come from the bank.
        assertThat(source(0, 1, NOW).pickGroups(Seniority.MID, "alice", (p, t) -> true)).isEmpty();
        // Three repeats are allowed: the story or the code group (three each) fits the limit.
        BankGroups groups = source(3, 1, NOW).pickGroups(Seniority.MID, "alice", (p, t) -> true).orElseThrow();
        assertThat(groups.seen()).isLessThanOrEqualTo(3);
    }
}
