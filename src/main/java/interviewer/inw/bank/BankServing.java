package interviewer.inw.bank;

import interviewer.inw.user.User;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;

/**
 * Records that a user was shown a stored question, so later assessments prefer questions they have not seen. One row
 * per user and question: a repeat updates it, so the table grows with what each user has seen, not with how often.
 * The question id has no foreign key because bank rows are retired, never deleted.
 */
@Entity
@Table(name = "bank_servings",
        uniqueConstraints = @UniqueConstraint(name = "uk_bank_servings_user_question",
                columnNames = {"user_id", "question_type", "question_id"}))
public class BankServing {

    /** A multiple-choice question; a plain string, so there is no enum constraint to keep in step. */
    static final String MC = "MC";

    /**
     * A question the user practised. Kept apart from {@link #MC} so practising never counts as "seen" in assessments,
     * which read only {@link #MC}.
     */
    static final String PRACTICE = "MCP";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @Column(name = "question_type", nullable = false, length = 10)
    private String questionType;

    @Column(name = "question_id", nullable = false)
    private long questionId;

    @Column(name = "first_served_at", nullable = false)
    private Instant firstServedAt;

    @Column(name = "last_served_at", nullable = false)
    private Instant lastServedAt;

    @Column(name = "times_served", nullable = false)
    private int timesServed;

    protected BankServing() {
    }

    BankServing(User user, String questionType, long questionId, Instant now) {
        this.user = user;
        this.questionType = questionType;
        this.questionId = questionId;
        this.firstServedAt = now;
        this.lastServedAt = now;
        this.timesServed = 1;
    }

    /** Served again. */
    void served(Instant now) {
        lastServedAt = now;
        timesServed++;
    }

    public Long getId() {
        return id;
    }

    public User getUser() {
        return user;
    }

    public String getQuestionType() {
        return questionType;
    }

    public long getQuestionId() {
        return questionId;
    }

    public Instant getFirstServedAt() {
        return firstServedAt;
    }

    public Instant getLastServedAt() {
        return lastServedAt;
    }

    public int getTimesServed() {
        return timesServed;
    }
}
