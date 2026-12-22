package interviewer.inw.learning;

import jakarta.persistence.*;

import java.time.Instant;

/**
 * The candidate's answer to the code review or the design question, and its grade. Older results hold coding (and
 * classic) answers here; their coding-only columns stay for them.
 */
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

    /** Older coding answers only: test cases passed and run; null when the code was not tested. */
    private Integer testsPassed;

    private Integer testsTotal;

    /** Older coding answers only: the AI's 0-10 rating of the code. */
    private Integer qualityScore;

    private Instant gradedAt;

    // The question as it was asked, as JSON, including what is hidden until grading (the planted issues or the
    // rubric), so the result page can show it afterwards. Older coding answers hold their problem here instead.
    // Nullable: results from before 2026-12-20 have none.
    @Column(columnDefinition = "TEXT")
    private String problemJson;

    @Column(columnDefinition = "TEXT")
    private String referenceSolution;

    /** Older coding answers only: whether the question had tests, so the reference was run before. */
    private Boolean solutionVerified;

    /**
     * What the grading found for each planted issue or rubric point, as JSON (see {@code grading.OpenGrading}); null
     * until graded, and in older results.
     */
    @Column(columnDefinition = "TEXT")
    private String detailsJson;

    protected AnswerEvaluation() {
    }

    public AnswerEvaluation(AnswerType type, String answer) {
        this.type = type;
        this.answer = answer;
    }

    void setResult(AssessmentResult result) {
        this.result = result;
    }

    public void complete(int score, String feedback, Instant gradedAt) {
        this.status = GradingStatus.DONE;
        this.score = score;
        this.feedback = feedback;
        this.gradedAt = gradedAt;
    }

    /** Graded: {@code detailsJson} says what was found for each planted issue or rubric point. */
    public void completeOpen(int score, String feedback, String detailsJson, Instant gradedAt) {
        complete(score, feedback, gradedAt);
        this.detailsJson = detailsJson;
    }

    /** Keeps the question as it was asked, so the result page can show it with the grading. */
    public void attachQuestion(String questionJson) {
        this.problemJson = questionJson;
    }

    public void fail(Instant gradedAt) {
        this.status = GradingStatus.FAILED;
        this.gradedAt = gradedAt;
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

    public String getDetailsJson() {
        return detailsJson;
    }

    public Boolean getSolutionVerified() {
        return solutionVerified;
    }
}
