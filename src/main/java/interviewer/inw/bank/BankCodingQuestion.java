package interviewer.inw.bank;

import interviewer.inw.assessment.GeneratedAssessment;
import interviewer.inw.assessment.Seniority;
import jakarta.persistence.*;

import java.time.Instant;
import java.util.List;

/**
 * A coding question with its hidden tests. The harness, the reference solution and the tests are for grading only:
 * they are stored here, on the server, and must never appear in a response to a browser.
 */
@Entity
@Table(name = "bank_coding_questions", indexes = {
        @Index(name = "idx_bank_coding_level_pattern", columnList = "seniority, pattern, retired")})
public class BankCodingQuestion {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Seniority seniority;

    @Column(nullable = false, length = 20)
    private String difficulty;

    /** The short pattern name (for example "Stack"), not the long description given to the model. */
    @Column(nullable = false, length = 60)
    private String pattern;

    @Column(nullable = false, length = 200)
    private String title;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String description;

    // "constraints" is a reserved word in some databases.
    @Column(name = "problem_constraints", columnDefinition = "TEXT")
    private String constraints;

    @Column(name = "starter_code", nullable = false, columnDefinition = "TEXT")
    private String starterCode;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String harness;

    @Column(name = "reference_solution", nullable = false, columnDefinition = "TEXT")
    private String referenceSolution;

    @Convert(converter = JsonColumns.Strings.class)
    @Column(name = "parameter_names", nullable = false, columnDefinition = "TEXT")
    private List<String> parameterNames;

    @Convert(converter = JsonColumns.Examples.class)
    @Column(nullable = false, columnDefinition = "TEXT")
    private List<GeneratedAssessment.Example> examples;

    @Convert(converter = JsonColumns.TestCases.class)
    @Column(name = "test_cases", nullable = false, columnDefinition = "TEXT")
    private List<GeneratedAssessment.TestCase> testCases;

    @Column(name = "test_count", nullable = false)
    private int testCount;

    @Column(name = "content_hash", nullable = false, unique = true, length = 64)
    private String contentHash;

    @Column(nullable = false)
    private boolean retired;

    @Column(name = "times_used", nullable = false)
    private int timesUsed;

    @Column(name = "last_used_at")
    private Instant lastUsedAt;

    @Column(nullable = false, length = 20)
    private String source;

    @Column(length = 60)
    private String model;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected BankCodingQuestion() {
    }

    public BankCodingQuestion(Seniority seniority, String pattern, GeneratedAssessment.CodingQuestion question,
                              String contentHash, String source, String model, Instant createdAt) {
        this.seniority = seniority;
        this.difficulty = question.difficulty();
        this.pattern = pattern;
        this.title = question.title();
        this.description = question.description();
        this.constraints = question.constraints();
        this.starterCode = question.starterCode();
        this.harness = question.harness();
        this.referenceSolution = question.referenceSolution();
        this.parameterNames = question.parameterNames();
        this.examples = question.examples();
        this.testCases = question.testCases();
        this.testCount = question.testCases() == null ? 0 : question.testCases().size();
        this.contentHash = contentHash;
        this.source = source;
        this.model = model;
        this.createdAt = createdAt;
    }

    public Long getId() {
        return id;
    }

    public Seniority getSeniority() {
        return seniority;
    }

    public String getDifficulty() {
        return difficulty;
    }

    public String getPattern() {
        return pattern;
    }

    public String getTitle() {
        return title;
    }

    public String getDescription() {
        return description;
    }

    public String getConstraints() {
        return constraints;
    }

    public String getStarterCode() {
        return starterCode;
    }

    public String getHarness() {
        return harness;
    }

    public String getReferenceSolution() {
        return referenceSolution;
    }

    public List<String> getParameterNames() {
        return parameterNames;
    }

    public List<GeneratedAssessment.Example> getExamples() {
        return examples;
    }

    public List<GeneratedAssessment.TestCase> getTestCases() {
        return testCases;
    }

    public int getTestCount() {
        return testCount;
    }

    public String getContentHash() {
        return contentHash;
    }

    public boolean isRetired() {
        return retired;
    }

    public void setRetired(boolean retired) {
        this.retired = retired;
    }

    public int getTimesUsed() {
        return timesUsed;
    }

    public Instant getLastUsedAt() {
        return lastUsedAt;
    }

    public String getSource() {
        return source;
    }

    public String getModel() {
        return model;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
