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

    // Seconds spent in each timed section. Nullable: results saved before time limits existed have none.
    private Integer multipleChoiceSeconds;

    private Integer codingSeconds;

    private Integer classicSeconds;

    @OneToMany(mappedBy = "result", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("questionNumber")
    private List<QuestionAttempt> attempts = new ArrayList<>();

    /** The coding and classic answers, graded in the background after submitting. */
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
        return new SectionSeconds(multipleChoiceSeconds, codingSeconds, classicSeconds);
    }

    public void setTimeUsed(SectionSeconds timeUsed) {
        this.multipleChoiceSeconds = timeUsed.multipleChoice();
        this.codingSeconds = timeUsed.coding();
        this.classicSeconds = timeUsed.classic();
    }

    public List<QuestionAttempt> getAttempts() {
        return attempts;
    }

    public List<AnswerEvaluation> getEvaluations() {
        return evaluations;
    }
}
