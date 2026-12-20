package interviewer.inw.learning;

import jakarta.persistence.*;

import java.time.Instant;

/** The candidate's answer to one coding question (older results: or the classic question), and its grade. */
@Entity
@Table(name = "answer_evaluations")
public class AnswerEvaluation {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "result_id", nullable = false)
    private AssessmentResult result;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private AnswerType type;

    @Column(columnDefinition = "TEXT")
    private String answer;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private GradingStatus status = GradingStatus.PENDING;

    /** 0-100, set when DONE. */
    private Integer score;

    @Column(columnDefinition = "TEXT")
    private String feedback;

    /** Coding only: test cases passed and run; null when the code was not tested. */
    private Integer testsPassed;

    private Integer testsTotal;

    /** Coding only: the AI's 0-10 rating of the code. */
    private Integer qualityScore;

    private Instant gradedAt;

    // Coding only: a snapshot of the problem and the reference solution for the solution panel, taken when the
    // result is saved. Nullable: results from before 2026-12-20 have none. Never holds the harness or hidden tests.
    @Column(columnDefinition = "TEXT")
    private String problemJson;

    @Column(columnDefinition = "TEXT")
    private String referenceSolution;

    /** Whether the question had tests, so the reference was run before; null in older results. */
    private Boolean solutionVerified;

    protected AnswerEvaluation() {
    }

    public AnswerEvaluation(AnswerType type, String answer) {
        this.type = type;
        this.answer = answer;
    }

    void setResult(AssessmentResult result) {
        this.result = result;
    }

    public void complete(int score, String feedback) {
        this.status = GradingStatus.DONE;
        this.score = score;
        this.feedback = feedback;
        this.gradedAt = Instant.now();
    }

    public void completeCoding(int score, String feedback, Integer testsPassed, Integer testsTotal, Integer qualityScore) {
        complete(score, feedback);
        this.testsPassed = testsPassed;
        this.testsTotal = testsTotal;
        this.qualityScore = qualityScore;
    }

    public void attachSolution(String problemJson, String referenceSolution, Boolean verified) {
        this.problemJson = problemJson;
        this.referenceSolution = referenceSolution;
        this.solutionVerified = verified;
    }

    public void fail() {
        this.status = GradingStatus.FAILED;
        this.gradedAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public AssessmentResult getResult() {
        return result;
    }

    public AnswerType getType() {
        return type;
    }

    public String getAnswer() {
        return answer;
    }

    public GradingStatus getStatus() {
        return status;
    }

    public Integer getScore() {
        return score;
    }

    public String getFeedback() {
        return feedback;
    }

    public Integer getTestsPassed() {
        return testsPassed;
    }

    public Integer getTestsTotal() {
        return testsTotal;
    }

    public Integer getQualityScore() {
        return qualityScore;
    }

    public Instant getGradedAt() {
        return gradedAt;
    }

    public String getProblemJson() {
        return problemJson;
    }

    public String getReferenceSolution() {
        return referenceSolution;
    }

    public Boolean getSolutionVerified() {
        return solutionVerified;
    }
}
