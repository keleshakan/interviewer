package interviewer.inw.bank;

import interviewer.inw.assessment.GeneratedAssessment;
import interviewer.inw.assessment.Seniority;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The bank against a real (in-memory H2) database. Not {@code @Transactional}: every item is saved in its own
 * transaction in production, so the test commits too and clears the tables before each test.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:bank-test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect"
})
class QuestionBankTest {

    @Autowired
    private QuestionBank bank;
    @Autowired
    private BankMultipleChoiceRepository mcRepository;
    @Autowired
    private BankCodingQuestionRepository codingRepository;

    @BeforeEach
    void emptyTheBank() {
        mcRepository.deleteAll();
        codingRepository.deleteAll();
    }

    private static McItem mc(String group, String topic, String question) {
        return new McItem(group, "PREDICT_OUTPUT", false, topic, "story".equals(group) ? "A team ships a service." : null,
                "code".equals(group) ? "int x = 1;\nSystem.out.println(x);" : null, question,
                List.of("Right", "Wrong one", "Wrong two", "Wrong three"), "Because.", "code".equals(group));
    }

    private static GeneratedAssessment.CodingQuestion coding(String title, String description, int tests) {
        List<GeneratedAssessment.TestCase> cases = new ArrayList<>();
        for (int i = 0; i < tests; i++) {
            cases.add(new GeneratedAssessment.TestCase("[" + i + "]\n" + i, String.valueOf(i)));
        }
        return new GeneratedAssessment.CodingQuestion(title, "Easy", description, List.of("nums", "target"),
                List.of(new GeneratedAssessment.Example("[1,2]\n3", "true")), "1 <= n <= 10^4",
                "class Solution { boolean f(int[] nums, int target) { return false; } }",
                "public class Main { public static void main(String[] a) { } }",
                "class Solution { boolean f(int[] nums, int target) { return true; } }", cases);
    }

    @Test
    void aSavedMultipleChoiceQuestionComesBackUnchanged() {
        SaveResult result = bank.saveMultipleChoice(Seniority.MID, List.of(mc("code", "Collections", "What prints?")));

        assertThat(result).isEqualTo(new SaveResult(1, 0));
        BankMultipleChoice row = mcRepository.findAll().getFirst();
        assertThat(row.getSeniority()).isEqualTo(Seniority.MID);
        assertThat(row.getCorrectAnswer()).isEqualTo("Right");
        assertThat(row.getWrongAnswers()).containsExactly("Wrong one", "Wrong two", "Wrong three");
        assertThat(row.getCode()).contains("System.out");
        assertThat(row.getScenario()).isNull();
        assertThat(row.isVerifiedByRun()).isTrue();
        assertThat(row.isRetired()).isFalse();
        assertThat(row.getTimesUsed()).isZero();
        assertThat(row.getSource()).isEqualTo("BANK_JOB");
        assertThat(row.getModel()).isNotBlank();
        assertThat(row.getCreatedAt()).isNotNull();
        assertThat(row.getContentHash()).hasSize(64);
    }

    @Test
    void aSavedCodingQuestionKeepsItsHarnessExamplesAndTests() {
        SaveResult result = bank.saveCoding(Seniority.JUNIOR,
                List.of(new CodingItem("Stack", coding("Valid Brackets", "Check the brackets.", 4))));

        assertThat(result).isEqualTo(new SaveResult(1, 0));
        BankCodingQuestion row = codingRepository.findAll().getFirst();
        assertThat(row.getPattern()).isEqualTo("Stack");
        assertThat(row.getParameterNames()).containsExactly("nums", "target");
        assertThat(row.getExamples()).containsExactly(new GeneratedAssessment.Example("[1,2]\n3", "true"));
        assertThat(row.getTestCases()).hasSize(4).first().isEqualTo(new GeneratedAssessment.TestCase("[0]\n0", "0"));
        assertThat(row.getTestCount()).isEqualTo(4);
        assertThat(row.getHarness()).startsWith("public class Main");
        assertThat(row.getReferenceSolution()).contains("class Solution");
        assertThat(row.getConstraints()).isEqualTo("1 <= n <= 10^4");
    }

    @Test
    void theSameQuestionIsSavedOnce() {
        McItem item = mc("concept", "Exceptions", "Which exception is checked?");

        bank.saveMultipleChoice(Seniority.JUNIOR, List.of(item));
        SaveResult again = bank.saveMultipleChoice(Seniority.JUNIOR, List.of(item));

        assertThat(again).isEqualTo(new SaveResult(0, 1));
        assertThat(mcRepository.count()).isEqualTo(1);
    }

    @Test
    void theSameTextForAnotherLevelIsAlsoADuplicate() {
        McItem item = mc("concept", "Exceptions", "Which exception is checked?");

        bank.saveMultipleChoice(Seniority.JUNIOR, List.of(item));
        SaveResult other = bank.saveMultipleChoice(Seniority.SENIOR, List.of(item));

        assertThat(other).isEqualTo(new SaveResult(0, 1));
    }

    @Test
    void aNearCopyOfTheSameLevelAndTopicIsRejected() {
        String original = "Which collection keeps insertion order and rejects duplicate elements "
                + "when you add the same value twice in a loop";
        bank.saveMultipleChoice(Seniority.MID, List.of(mc("concept", "Collections", original)));

        SaveResult near = bank.saveMultipleChoice(Seniority.MID,
                List.of(mc("concept", "Collections", original + " repeatedly")));
        SaveResult otherTopic = bank.saveMultipleChoice(Seniority.MID,
                List.of(mc("concept", "Java Language", original + " repeatedly")));

        assertThat(near).isEqualTo(new SaveResult(0, 1));
        // The check compares within one level and topic, so another topic is not compared.
        assertThat(otherTopic).isEqualTo(new SaveResult(1, 0));
    }

    @Test
    void aNearCopyInTheSameBatchIsRejected() {
        String original = "Which collection keeps insertion order and rejects duplicate elements "
                + "when you add the same value twice in a loop";

        SaveResult result = bank.saveMultipleChoice(Seniority.MID, List.of(
                mc("concept", "Collections", original), mc("concept", "Collections", original + " again")));

        assertThat(result).isEqualTo(new SaveResult(1, 1));
    }

    @Test
    void aCodingQuestionWithTooFewTestsIsNotSaved() {
        SaveResult result = bank.saveCoding(Seniority.JUNIOR, List.of(
                new CodingItem("Stack", coding("Two tests", "Only two.", 2)),
                new CodingItem("Stack", coding("Three tests", "Exactly three.", 3))));

        assertThat(result).isEqualTo(new SaveResult(1, 0));
        assertThat(codingRepository.findAll()).extracting(BankCodingQuestion::getTitle).containsExactly("Three tests");
    }

    @Test
    void aNearCopyOfACodingQuestionIsRejected() {
        String description = "Given a string of brackets decide whether every opening bracket has a matching "
                + "closing bracket in the right order and return the answer as a boolean value";
        bank.saveCoding(Seniority.JUNIOR, List.of(new CodingItem("Stack", coding("Valid Brackets", description, 3))));

        SaveResult near = bank.saveCoding(Seniority.JUNIOR,
                List.of(new CodingItem("Stack", coding("Valid Brackets 2", description + " please", 3))));

        assertThat(near).isEqualTo(new SaveResult(0, 1));
    }

    @Test
    void anIncompleteItemDoesNotBlockTheOthers() {
        McItem threeOptions = new McItem("concept", "PREDICT_OUTPUT", false, "Collections", null, null, "Broken?",
                List.of("Right", "Wrong one", "Wrong two"), "Because.", false);
        McItem noTopic = new McItem("concept", "PREDICT_OUTPUT", false, null, null, null, "No topic?",
                List.of("A", "B", "C", "D"), "Because.", false);

        SaveResult result = bank.saveMultipleChoice(Seniority.JUNIOR, List.of(threeOptions, noTopic,
                mc("concept", "Collections", "A good question about lists?")));

        assertThat(result).isEqualTo(new SaveResult(1, 0));
        assertThat(mcRepository.count()).isEqualTo(1);
    }

    @Test
    void countsPerLevelGroupTopicAndPattern() {
        bank.saveMultipleChoice(Seniority.JUNIOR, List.of(mc("story", "Collections", "Story question one about maps?"),
                mc("story", "Exceptions", "Story question two about errors?")));
        bank.saveMultipleChoice(Seniority.JUNIOR, List.of(mc("concept", "Collections", "Concept question about sets?")));
        bank.saveMultipleChoice(Seniority.SENIOR, List.of(mc("code", "Concurrency", "Code question about threads?")));
        bank.saveCoding(Seniority.MID, List.of(new CodingItem("Sliding window", coding("Longest run", "First.", 3)),
                new CodingItem("Sliding window", coding("Shortest run", "Second one is unrelated text.", 3)),
                new CodingItem("Binary search", coding("Find index", "Third problem entirely different.", 3))));

        BankStats stats = bank.stats();

        assertThat(stats.total()).isEqualTo(7);
        assertThat(stats.totalMc()).isEqualTo(4);
        assertThat(stats.totalCoding()).isEqualTo(3);
        assertThat(stats.levels()).extracting(BankStats.LevelStats::level).containsExactly("junior", "mid", "senior");
        BankStats.LevelStats junior = stats.levels().get(0);
        assertThat(junior.mc()).isEqualTo(3);
        assertThat(junior.groups()).containsExactly(
                org.assertj.core.api.Assertions.entry("story", 2),
                org.assertj.core.api.Assertions.entry("code", 0),
                org.assertj.core.api.Assertions.entry("concept", 1));
        // Most questions first, then by name.
        assertThat(junior.topics()).containsExactly(new BankStats.TopicCount("Collections", 2),
                new BankStats.TopicCount("Exceptions", 1));
        assertThat(stats.levels().get(1).patterns()).containsExactly(new BankStats.PatternCount("Sliding window", 2),
                new BankStats.PatternCount("Binary search", 1));
        assertThat(stats.levels().get(2).groups().get("code")).isEqualTo(1);

        BankCounts counts = bank.counts();
        assertThat(counts.of(Seniority.JUNIOR)).isEqualTo(new BankCounts.Level(2, 0, 1, 0));
        assertThat(counts.of(Seniority.MID).coding()).isEqualTo(3);
        assertThat(counts.of(Seniority.SENIOR)).isEqualTo(new BankCounts.Level(0, 1, 0, 0));
    }

    @Test
    void retiredQuestionsAreNotCountedButAreReported() {
        bank.saveMultipleChoice(Seniority.JUNIOR, List.of(mc("story", "Collections", "Retired soon question here?"),
                mc("story", "Exceptions", "Staying question about exceptions thrown?")));
        BankMultipleChoice retired = mcRepository.findAll().getFirst();
        retired.setRetired(true);
        mcRepository.save(retired);

        BankStats stats = bank.stats();

        assertThat(stats.totalMc()).isEqualTo(1);
        assertThat(stats.retired()).isEqualTo(1);
        assertThat(bank.counts().of(Seniority.JUNIOR).story()).isEqualTo(1);
    }

    @Test
    void anEmptyBankHasAllThreeLevelsWithZeros() {
        BankStats stats = bank.stats();

        assertThat(stats.total()).isZero();
        assertThat(stats.levels()).hasSize(3).allSatisfy(level -> {
            assertThat(level.mc()).isZero();
            assertThat(level.topics()).isEmpty();
        });
    }
}
