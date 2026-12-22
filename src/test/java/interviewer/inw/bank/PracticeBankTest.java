package interviewer.inw.bank;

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
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

/** Practice picking and recording against an in-memory H2 database. */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:practice-bank-test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect"
})
class PracticeBankTest {

    private static final Instant NOW = Instant.parse("2026-12-22T10:00:00Z");

    @Autowired
    private BankMultipleChoiceRepository mcRepository;
    @Autowired
    private BankServingRepository servingRepository;
    @Autowired
    private UserRepository users;
    @Autowired
    private PlatformTransactionManager transactionManager;

    private int hashes;
    private User alice;
    private User bob;

    @BeforeEach
    void emptyEverything() {
        servingRepository.deleteAll();
        mcRepository.deleteAll();
        users.deleteAll();
        alice = users.save(new User("alice", "x"));
        bob = users.save(new User("bob", "x"));
    }

    private PracticeBank bank() {
        return new PracticeBank(mcRepository, servingRepository, users, Clock.fixed(NOW, ZoneOffset.UTC),
                transactionManager, () -> new Random(5));
    }

    private BankMultipleChoice mc(Seniority level, String topic, String name, boolean retired) {
        BankMultipleChoice row = new BankMultipleChoice(level, "concept", "kind", false, topic, null, null,
                name + "?", "Right " + name, List.of("Wrong a", "Wrong b", "Wrong c"), "Because " + name, false,
                "hash-" + (hashes++), "BANK_JOB", "model", NOW);
        row.setRetired(retired);
        return mcRepository.save(row);
    }

    @Test
    void onlyTheLevelAndTopicsAskedForAreServedAndRetiredQuestionsAreLeftOut() {
        BankMultipleChoice wanted = mc(Seniority.MID, "Collections", "a", false);
        mc(Seniority.MID, "Collections", "retired", true);
        mc(Seniority.MID, "Exceptions", "other topic", false);
        mc(Seniority.SENIOR, "Collections", "other level", false);

        List<PracticeQuestion> picked = bank().pick(Seniority.MID, List.of("Collections"), 10, "alice");

        assertThat(picked).extracting(PracticeQuestion::bankId).containsExactly(wanted.getId());
        PracticeQuestion question = picked.getFirst();
        assertThat(question.options()).hasSize(4).contains("Right a");
        assertThat(question.options().get(question.correctIndex())).isEqualTo("Right a");
        assertThat(question.explanation()).isEqualTo("Because a");
    }

    @Test
    void anEmptyBankOrUnknownUserGivesNothing() {
        assertThat(bank().pick(Seniority.MID, List.of("Collections"), 5, "alice")).isEmpty();
        mc(Seniority.MID, "Collections", "a", false);
        assertThat(bank().pick(Seniority.MID, List.of("Collections"), 5, "nobody")).isEmpty();
    }

    @Test
    void practisedAndAssessmentQuestionsComeLast() {
        BankMultipleChoice practised = mc(Seniority.MID, "Collections", "practised", false);
        BankMultipleChoice inAssessment = mc(Seniority.MID, "Collections", "assessed", false);
        BankMultipleChoice fresh = mc(Seniority.MID, "Collections", "fresh", false);
        PracticeBank bank = bank();
        bank.markPracticed("alice", practised.getId());
        bank.markPracticed("alice", practised.getId());
        servingRepository.save(new BankServing(alice, BankServing.MC, inAssessment.getId(), NOW));

        List<PracticeQuestion> picked = bank.pick(Seniority.MID, List.of("Collections"), 3, "alice");

        assertThat(picked).extracting(PracticeQuestion::bankId)
                .containsExactly(fresh.getId(), inAssessment.getId(), practised.getId());
    }

    @Test
    void practiceIsWrittenAsMcpAndAssessmentsDoNotSeeIt() {
        BankMultipleChoice q = mc(Seniority.MID, "Collections", "a", false);

        bank().markPracticed("alice", q.getId());
        bank().markPracticed("alice", q.getId());

        assertThat(servingRepository.servedIds(alice.getId(), "MC")).isEmpty();
        assertThat(servingRepository.servedIds(alice.getId(), "MCP")).containsExactly(q.getId());
        assertThat(servingRepository.findByUserIdAndQuestionTypeAndQuestionId(alice.getId(), "MCP", q.getId())
                .orElseThrow().getTimesServed()).isEqualTo(2);
    }

    @Test
    void practisingIsPerUser() {
        BankMultipleChoice q = mc(Seniority.MID, "Collections", "a", false);

        bank().markPracticed("alice", q.getId());

        assertThat(servingRepository.servedIds(bob.getId(), "MCP")).isEmpty();
    }

    @Test
    void pickingAloneMarksNothing() {
        mc(Seniority.MID, "Collections", "a", false);

        bank().pick(Seniority.MID, List.of("Collections"), 5, "alice");

        assertThat(servingRepository.findAll()).isEmpty();
    }
}
