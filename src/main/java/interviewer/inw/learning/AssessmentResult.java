package interviewer.inw.learning;

import interviewer.inw.assessment.Seniority;
import interviewer.inw.user.User;
import jakarta.persistence.*;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** One submitted assessment of a user; its questions are stored as {@link QuestionAttempt}s. */
@Entity
@Table(name = "assessment_results")
public class AssessmentResult {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Seniority seniority;

    @Column(nullable = false)
    private int correctCount;

    @Column(nullable = false)
    private int totalCount;

    @Column(nullable = false)
    private Instant completedAt;

    // Seconds spent in each timed section. Nullable: results saved before time limits existed have none, and results
    // from before 2026-12-21 have the two coding columns instead of the code review and design ones.
    private Integer multipleChoiceSeconds;

    private Integer codingSeconds;

    private Integer secondCodingSeconds;

    private Integer codeReviewSeconds;

    private Integer designSeconds;

    // How often and how long the candidate left the page (FocusLoss). Null for results saved before it was recorded.
    private Integer timesLeft;

    private Integer secondsAway;

    /**
     * Only in results from before 2026-12-13, when the last section was an unscored classic question; the
     * assessment now ends with a second coding question instead.
     */
    @Column(columnDefinition = "TEXT")
    private String classicAnswer;

    @OneToMany(mappedBy = "result", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("questionNumber")
    private List<QuestionAttempt> attempts = new ArrayList<>();

    /** The coding answers, graded in the background after submitting (older results have one coding answer). */
    @OneToMany(mappedBy = "result", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<AnswerEvaluation> evaluations = new ArrayList<>();

    protected AssessmentResult() {
    }

    public AssessmentResult(User user, Seniority seniority, int correctCount, int totalCount, Instant completedAt) {
        this.user = user;
        this.seniority = seniority;
        this.correctCount = correctCount;
        this.totalCount = totalCount;
        this.completedAt = completedAt;
    }

    public void addAttempt(QuestionAttempt attempt) {
        attempt.setResult(this);
        attempts.add(attempt);
    }

    public void addEvaluation(AnswerEvaluation evaluation) {
        evaluation.setResult(this);
        evaluations.add(evaluation);
    }

    public Long getId() {
        return id;
    }

    public User getUser() {
        return user;
    }

    public Seniority getSeniority() {
        return seniority;
    }

    public int getCorrectCount() {
        return correctCount;
    }

    public int getTotalCount() {
        return totalCount;
    }

    public Instant getCompletedAt() {
        return completedAt;
    }

    public SectionSeconds getTimeUsed() {
        return new SectionSeconds(multipleChoiceSeconds, codeReviewSeconds, designSeconds);
    }

    public void setTimeUsed(SectionSeconds timeUsed) {
        this.multipleChoiceSeconds = timeUsed.multipleChoice();
        this.codeReviewSeconds = timeUsed.codeReview();
        this.designSeconds = timeUsed.design();
    }

    public List<QuestionAttempt> getAttempts() {
        return attempts;
    }

    /** Null for results saved before leaving the page was recorded. */
    public FocusLoss getFocusLoss() {
        return timesLeft == null ? null : new FocusLoss(timesLeft, secondsAway == null ? 0 : secondsAway);
    }

    public void setFocusLoss(FocusLoss focusLoss) {
        this.timesLeft = focusLoss.timesLeft();
        this.secondsAway = focusLoss.secondsAway();
    }

    public String getClassicAnswer() {
        return classicAnswer;
    }


    public List<AnswerEvaluation> getEvaluations() {
        return evaluations;
    }
}
