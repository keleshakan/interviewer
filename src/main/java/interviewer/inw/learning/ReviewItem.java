package interviewer.inw.learning;

import interviewer.inw.user.User;
import jakarta.persistence.*;

import java.time.Instant;

/**
 * One question a user got wrong, waiting to be reviewed. One row per user and question text (see
 * {@link QuestionFingerprint}); the question itself is rebuilt from the snapshot in the attempt row.
 */
@Entity
@Table(name = "review_items",
        uniqueConstraints = @UniqueConstraint(name = "uk_review_items_user_hash", columnNames = {"user_id", "content_hash"}),
        indexes = @Index(name = "idx_review_items_user_due", columnList = "user_id, due_at"))
public class ReviewItem {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false, foreignKey = @ForeignKey(name = "fk_review_items_user"))
    private User user;

    @Column(name = "content_hash", nullable = false, length = 64)
    private String contentHash;

    /** The latest attempt of this question. No foreign key: the snapshot may outlive pruned rows, and a missing row is skipped. */
    @Column(name = "attempt_id", nullable = false)
    private Long attemptId;

    @Column(name = "leitner_box", nullable = false)
    private int leitnerBox;

    @Column(name = "due_at", nullable = false)
    private Instant dueAt;

    @Column(name = "last_reviewed_at")
    private Instant lastReviewedAt;

    @Column(name = "times_correct", nullable = false)
    private int timesCorrect;

    @Column(name = "times_wrong", nullable = false)
    private int timesWrong;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    /**
     * Optimistic lock: two writers of the same row cannot both win. The default keeps rows created before this column
     * existed at 0 (ddl-auto adds the column), so they never hold a null version.
     */
    @Version
    @Column(name = "version", columnDefinition = "bigint default 0")
    private Long version;

    protected ReviewItem() {
    }

    /** A question missed for the first time: box 1, due after the first gap. */
    ReviewItem(User user, String contentHash, Long attemptId, Instant now) {
        this.user = user;
        this.contentHash = contentHash;
        this.attemptId = attemptId;
        this.createdAt = now;
        Leitner.Step step = Leitner.afterWrong(now);
        this.leitnerBox = step.box();
        this.dueAt = step.dueAt();
        this.timesWrong = 1;
    }

    /** Missed again in an assessment: back to box 1, pointing at the newest attempt. */
    void missedAgain(Long attemptId, Instant now) {
        this.attemptId = attemptId;
        this.timesWrong++;
        moveTo(Leitner.afterWrong(now));
    }

    /**
     * Answered in a review session. A wrong answer keeps the attempt id and only counts the miss. An item that is no
     * longer due (answered in another session a moment ago) stays as it is, so one question cannot advance twice.
     */
    void reviewed(boolean correct, Instant now) {
        if (dueAt.isAfter(now)) {
            return;
        }
        if (correct) {
            advance(now);
        } else {
            timesWrong++;
            moveTo(Leitner.afterWrong(now));
        }
        lastReviewedAt = now;
    }

    /** Answered correctly in a later assessment. */
    void advance(Instant now) {
        timesCorrect++;
        moveTo(Leitner.afterCorrect(leitnerBox, now));
    }

    /** Pushes an item whose question cannot be rebuilt out of the due list; a new miss resets the date. */
    void postponeTo(Instant until) {
        this.dueAt = until;
    }

    private void moveTo(Leitner.Step step) {
        this.leitnerBox = step.box();
        this.dueAt = step.dueAt();
    }

    public Long getId() {
        return id;
    }

    public User getUser() {
        return user;
    }

    public String getContentHash() {
        return contentHash;
    }

    public Long getAttemptId() {
        return attemptId;
    }

    public int getLeitnerBox() {
        return leitnerBox;
    }

    public Instant getDueAt() {
        return dueAt;
    }

    public Instant getLastReviewedAt() {
        return lastReviewedAt;
    }

    public int getTimesCorrect() {
        return timesCorrect;
    }

    public int getTimesWrong() {
        return timesWrong;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
