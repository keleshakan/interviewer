package interviewer.inw.learning;

import jakarta.persistence.*;

/**
 * How the user answered one multiple-choice question. Answers are stored as text, not as option indexes,
 * because the options are shuffled per assessment.
 */
@Entity
@Table(name = "question_attempts", indexes = @Index(name = "idx_question_attempts_topic", columnList = "topic"))
public class QuestionAttempt {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "result_id", nullable = false)
    private AssessmentResult result;

    /** 1-based position of the question in its assessment. */
    @Column(nullable = false)
    private int questionNumber;

    @Column(nullable = false, length = 100)
    private String topic;

    @Column(columnDefinition = "TEXT")
    private String scenario;

    /** The question's code snippet; null when it has none. */
    @Column(columnDefinition = "TEXT")
    private String code;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String question;

    /** Null when the question was left unanswered. */
    @Column(columnDefinition = "TEXT")
    private String yourAnswer;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String correctAnswer;

    @Column(nullable = false)
    private boolean correct;

    @Column(columnDefinition = "TEXT")
    private String explanation;

    /**
     * All four options in the order they were shown, as a JSON array of strings, so history can rebuild the whole
     * question. Null in rows saved before it was kept.
     */
    @Column(name = "options_json", columnDefinition = "TEXT")
    private String optionsJson;

    protected QuestionAttempt() {
    }

    public QuestionAttempt(int questionNumber, String topic, String scenario, String code, String question,
                           String yourAnswer, String correctAnswer, boolean correct, String explanation) {
        this.questionNumber = questionNumber;
        this.topic = topic;
        this.scenario = scenario;
        this.code = code;
        this.question = question;
        this.yourAnswer = yourAnswer;
        this.correctAnswer = correctAnswer;
        this.correct = correct;
        this.explanation = explanation;
    }

    public QuestionAttempt(int questionNumber, String topic, String scenario, String code, String question,
                           String yourAnswer, String correctAnswer, boolean correct, String explanation,
                           String optionsJson) {
        this(questionNumber, topic, scenario, code, question, yourAnswer, correctAnswer, correct, explanation);
        this.optionsJson = optionsJson;
    }

    void setResult(AssessmentResult result) {
        this.result = result;
    }

    public Long getId() {
        return id;
    }

    public AssessmentResult getResult() {
        return result;
    }

    public int getQuestionNumber() {
        return questionNumber;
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

    public String getYourAnswer() {
        return yourAnswer;
    }

    public String getCorrectAnswer() {
        return correctAnswer;
    }

    public boolean isCorrect() {
        return correct;
    }

    public String getExplanation() {
        return explanation;
    }

    public String getOptionsJson() {
        return optionsJson;
    }
}
