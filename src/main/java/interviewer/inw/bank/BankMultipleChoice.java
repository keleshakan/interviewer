package interviewer.inw.bank;

import interviewer.inw.assessment.Seniority;
import jakarta.persistence.*;

import java.time.Instant;
import java.util.List;

/**
 * A multiple-choice question that passed every check. The correct answer is kept apart from the three wrong ones, so
 * whoever serves the question decides the order. Never sent to a browser as it is.
 */
@Entity
@Table(name = "bank_mc_questions", indexes = {
        @Index(name = "idx_bank_mc_level_group", columnList = "seniority, question_group, retired"),
        @Index(name = "idx_bank_mc_level_topic", columnList = "seniority, topic")})
public class BankMultipleChoice {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Seniority seniority;

    /** "story", "code" or "concept". */
    @Column(name = "question_group", nullable = false, length = 10)
    private String questionGroup;

    @Column(nullable = false, length = 40)
    private String kind;

    @Column(name = "asks_what_is_wrong", nullable = false)
    private boolean asksWhatIsWrong;

    @Column(nullable = false, length = 100)
    private String topic;

    @Column(columnDefinition = "TEXT")
    private String scenario;

    @Column(columnDefinition = "TEXT")
    private String code;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String question;

    @Column(name = "correct_answer", nullable = false, columnDefinition = "TEXT")
    private String correctAnswer;

    /** The three wrong options only; the mistakes behind them are not kept. */
    @Convert(converter = JsonColumns.Strings.class)
    @Column(name = "wrong_answers", nullable = false, columnDefinition = "TEXT")
    private List<String> wrongAnswers;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String explanation;

    @Column(name = "verified_by_run", nullable = false)
    private boolean verifiedByRun;

    /** Global: the same text is one question whatever its level. */
    @Column(name = "content_hash", nullable = false, unique = true, length = 64)
    private String contentHash;

    /** A bad question can be switched off by SQL without deleting it. */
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

    protected BankMultipleChoice() {
    }

    public BankMultipleChoice(Seniority seniority, String questionGroup, String kind, boolean asksWhatIsWrong,
                              String topic, String scenario, String code, String question, String correctAnswer,
                              List<String> wrongAnswers, String explanation, boolean verifiedByRun,
                              String contentHash, String source, String model, Instant createdAt) {
        this.seniority = seniority;
        this.questionGroup = questionGroup;
        this.kind = kind;
        this.asksWhatIsWrong = asksWhatIsWrong;
        this.topic = topic;
        this.scenario = scenario;
        this.code = code;
        this.question = question;
        this.correctAnswer = correctAnswer;
        this.wrongAnswers = wrongAnswers;
        this.explanation = explanation;
        this.verifiedByRun = verifiedByRun;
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

    public String getQuestionGroup() {
        return questionGroup;
    }

    public String getKind() {
        return kind;
    }

    public boolean isAsksWhatIsWrong() {
        return asksWhatIsWrong;
    }

    public String getTopic() {
        return topic;
    }

    public String getScenario() {
        return scenario;
    }

    public String getCode() {
        return code;
    }

    public String getQuestion() {
        return question;
    }

    public String getCorrectAnswer() {
        return correctAnswer;
    }

    public List<String> getWrongAnswers() {
        return wrongAnswers;
    }

    public String getExplanation() {
        return explanation;
    }

    public boolean isVerifiedByRun() {
        return verifiedByRun;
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
