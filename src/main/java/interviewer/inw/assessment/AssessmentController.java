package interviewer.inw.assessment;

import interviewer.inw.grading.GradingService;
import interviewer.inw.learning.AssessmentPoints;
import interviewer.inw.learning.FocusLoss;
import interviewer.inw.learning.GradedQuestion;
import interviewer.inw.learning.LearningService;
import interviewer.inw.learning.SectionSeconds;
import interviewer.inw.llm.LlmException;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.io.Serializable;
import java.security.Principal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@RestController
@RequestMapping("/api/assessment")
public class AssessmentController {

    // Answers stay server-side so the browser never receives the correct options before submitting.
    private static final String SESSION_KEY = "currentAssessment";
    /**
     * When the candidate left the page during the assessment. Kept apart from {@link StoredAssessment} so a focus
     * report can never overwrite the section state written by a concurrent advance or submit.
     */
    private static final String FOCUS_KEY = "assessmentFocus";

    /**
     * How long after a section's deadline its answers are still accepted. The browser submits by itself at the
     * deadline; this covers the network and browsers that slow down timers in background tabs.
     */
    static final Duration GRACE = Duration.ofSeconds(60);

    /**
     * Leaving the page this many times ends the assessment: the first leave gets a warning, the second one submits
     * everything the candidate has answered so far (see {@link #end}).
     */
    static final int MAX_LEAVES = 2;

    private final GenerationJobs generationJobs;
    private final LearningService learningService;
    private final GradingService gradingService;
    private final Clock clock;
    private final TimeLimits timeLimits;

    public AssessmentController(GenerationJobs generationJobs, LearningService learningService,
                                GradingService gradingService, Clock clock, TimeLimits timeLimits) {
        this.generationJobs = generationJobs;
        this.learningService = learningService;
        this.gradingService = gradingService;
        this.clock = clock;
        this.timeLimits = timeLimits;
    }

    /** The time limits of every level in seconds, keyed by level ("junior", "mid", "senior"). */
    @GetMapping("/time-limits")
    public Map<String, SectionSeconds> timeLimits() {
        Map<String, SectionSeconds> limits = new LinkedHashMap<>();
        for (Seniority level : Seniority.values()) {
            limits.put(level.value(), timeLimits.limits(level));
        }
        return limits;
    }

    /**
     * Hands out the assessment the session's generation job prepared (see {@link GenerationController}) and starts
     * the clock now, not when the job finished: the candidate may not have been watching. Replaces any assessment
     * in progress.
     */
    @PostMapping("/start")
    public ResponseEntity<?> start(HttpSession session) {
        String jobId = (String) session.getAttribute(GenerationController.SESSION_KEY);
        GenerationJob job = generationJobs.find(jobId).orElse(null);
        if (job == null) {
            session.removeAttribute(GenerationController.SESSION_KEY);
            return GenerationController.noJob();
        }
        Optional<GeneratedAssessment> assessment = generationJobs.claim(jobId);
        if (assessment.isEmpty()) {
            return conflict(switch (job.status()) {
                case FAILED -> job.message();
                case CANCELLED -> "Preparing the assessment was cancelled.";
                default -> "The assessment is not ready yet.";
            });
        }
        session.removeAttribute(GenerationController.SESSION_KEY);
        return ResponseEntity.ok(begin(session, job.level(), assessment.get()));
    }

    /** Puts the assessment into the session with the multiple-choice clock starting now. */
    AssessmentView begin(HttpSession session, Seniority seniority, GeneratedAssessment assessment) {
        String id = UUID.randomUUID().toString();
        Instant now = clock.instant();
        StoredAssessment stored = StoredAssessment.start(id, seniority, timeLimits.limits(seniority), assessment, now);
        session.setAttribute(SESSION_KEY, stored);
        session.removeAttribute(FOCUS_KEY);
        return AssessmentView.from(id, seniority, assessment, TimingView.of(stored, now));
    }

    /**
     * The current section's clock, without changing anything. The page calls this every few minutes during a
     * section: the request keeps the session alive (otherwise it expires after 30 idle minutes, shorter than the
     * longest sections), and the answer corrects the countdown.
     */
    @GetMapping("/timing")
    public ResponseEntity<?> timing(@RequestParam String assessmentId, HttpSession session) {
        StoredAssessment stored = (StoredAssessment) session.getAttribute(SESSION_KEY);
        ResponseEntity<?> problem = checkActive(stored, assessmentId);
        if (problem != null) {
            return problem;
        }
        return ResponseEntity.ok(TimingView.of(stored, clock.instant()));
    }

    /**
     * The page reports each time the candidate leaves it (another tab, window or application) and comes back.
     * The server counts the leaves and measures the time away with its own clock. The {@link #MAX_LEAVES}th leave
     * ends the assessment: the page then sends its answers to {@link #end}.
     */
    @PostMapping("/focus")
    public ResponseEntity<?> focus(@RequestBody FocusRequest request, HttpSession session) {
        StoredAssessment stored = (StoredAssessment) session.getAttribute(SESSION_KEY);
        ResponseEntity<?> problem = checkActive(stored, request.assessmentId());
        if (problem != null) {
            return problem;
        }
        FocusLog log = focusLog(session, stored.id());
        if (log == null) {
            log = FocusLog.start(stored.id());
        }
        Instant now = clock.instant();
        FocusLog updated = switch (String.valueOf(request.state())) {
            case "left" -> log.left(now);
            case "back" -> log.back(now);
            default -> null;
        };
        if (updated == null) {
            return ResponseEntity.badRequest().body(Map.of("message", "Unknown focus state: " + request.state()));
        }
        session.setAttribute(FOCUS_KEY, updated);
        return ResponseEntity.noContent().build();
    }

    /**
     * Ends the current section (multiple choice or the first coding question) with its answers and starts the clock
     * of the next one.
     * A section can't be reopened, so its answers are final here.
     */
    @PostMapping("/advance")
    public ResponseEntity<?> advance(@RequestBody AdvanceRequest request, HttpSession session) {
        StoredAssessment stored = (StoredAssessment) session.getAttribute(SESSION_KEY);
        ResponseEntity<?> problem = checkActive(stored, request.assessmentId());
        if (problem != null) {
            return problem;
        }
        if (endedByLeaving(session, stored)) {
            return conflict(ENDED_BY_LEAVING);
        }
        Section section = Section.fromValue(request.section()).orElse(null);
        if (section != stored.section()) {
            return conflict("This section has already ended. Please continue with the "
                    + stored.section().value() + " section.");
        }

        Instant now = clock.instant();
        boolean late = isLate(stored, now);
        int seconds = secondsUsed(stored, now);
        StoredAssessment updated = switch (section) {
            case MULTIPLE_CHOICE -> stored.endMultipleChoice(late ? null : request.multipleChoiceAnswers(), seconds, now);
            case CODING -> stored.endCoding(late ? "" : request.codingAnswer(), seconds, now);
            case SECOND_CODING -> null;
        };
        if (updated == null) {
            return conflict("The second coding question is the last section: submit the assessment to finish it.");
        }
        session.setAttribute(SESSION_KEY, updated);
        return ResponseEntity.ok(new AdvanceResult(TimingView.of(updated, now), late));
    }

    @PostMapping("/submit")
    public ResponseEntity<?> submit(@RequestBody SubmissionRequest request, HttpSession session, Principal principal) {
        StoredAssessment stored = (StoredAssessment) session.getAttribute(SESSION_KEY);
        ResponseEntity<?> problem = checkActive(stored, request.assessmentId());
        if (problem != null) {
            return problem;
        }
        if (stored.section() != Section.SECOND_CODING) {
            return conflict("Finish the earlier sections before submitting.");
        }
        Instant now = clock.instant();
        boolean late = isLate(stored, now) || isLateAfterLeaving(session, stored, now);
        String secondCodingAnswer = late ? "" : orEmpty(request.codingAnswer());
        SectionSeconds timeUsed = stored.timeUsed().withSecondCoding(secondsUsed(stored, now));
        return ResponseEntity.ok(finish(stored, secondCodingAnswer, timeUsed, late, now, session, principal));
    }

    /**
     * Ends the assessment after the candidate left the page for the {@link #MAX_LEAVES}th time: the answers of the
     * current section are taken from the request, sections not reached yet stay unanswered, and everything is graded
     * as with {@link #submit}. Answers arriving more than {@link #GRACE} after that leave are not counted.
     */
    @PostMapping("/end")
    public ResponseEntity<?> end(@RequestBody AdvanceRequest request, HttpSession session, Principal principal) {
        StoredAssessment stored = (StoredAssessment) session.getAttribute(SESSION_KEY);
        ResponseEntity<?> problem = checkActive(stored, request.assessmentId());
        if (problem != null) {
            return problem;
        }
        if (!endedByLeaving(session, stored)) {
            return conflict("The assessment ends early only after you leave the page " + MAX_LEAVES + " times.");
        }
        Instant now = clock.instant();
        // Answers of another section (an advance the page did not see yet) are not this section's answers.
        boolean late = isLate(stored, now) || isLateAfterLeaving(session, stored, now)
                || Section.fromValue(request.section()).orElse(null) != stored.section();
        int seconds = secondsUsed(stored, now);
        StoredAssessment ended = switch (stored.section()) {
            case MULTIPLE_CHOICE -> stored.endMultipleChoice(late ? null : request.multipleChoiceAnswers(), seconds, now)
                    .endCoding("", 0, now);
            case CODING -> stored.endCoding(late ? "" : request.codingAnswer(), seconds, now);
            case SECOND_CODING -> stored;
        };
        String secondCodingAnswer = stored.section() == Section.SECOND_CODING && !late
                ? orEmpty(request.codingAnswer()) : "";
        SectionSeconds timeUsed = ended.timeUsed()
                .withSecondCoding(stored.section() == Section.SECOND_CODING ? seconds : 0);
        return ResponseEntity.ok(finish(ended, secondCodingAnswer, timeUsed, late, now, session, principal));
    }

    /** Grades the multiple-choice answers, saves the result, starts grading the code and clears the session. */
    private SubmissionResult finish(StoredAssessment stored, String secondCodingAnswer, SectionSeconds timeUsed,
                                    boolean late, Instant now, HttpSession session, Principal principal) {
        FocusLog log = focusLog(session, stored.id());
        FocusLoss focusLoss = log == null ? FocusLoss.NONE : log.result(now);
        boolean endedByLeaving = log != null && log.endedAt() != null;
        GeneratedAssessment assessment = stored.assessment();

        List<GeneratedAssessment.MultipleChoiceQuestion> questions = assessment.multipleChoiceQuestions();
        List<QuestionResult> results = new ArrayList<>();
        List<GradedQuestion> graded = new ArrayList<>();
        int correct = 0;
        for (int i = 0; i < questions.size(); i++) {
            Integer answer = stored.multipleChoiceAnswers().get(i);
            GeneratedAssessment.MultipleChoiceQuestion q = questions.get(i);
            boolean isCorrect = answer != null && answer == q.correctOptionIndex();
            if (isCorrect) {
                correct++;
            }
            results.add(new QuestionResult(answer, q.correctOptionIndex(), isCorrect, q.explanation()));
            graded.add(new GradedQuestion(q, answer, isCorrect));
        }

        // Saved before clearing the session, so a failed save can be retried by submitting again.
        Long resultId = learningService.record(principal.getName(), stored.level(), graded,
                List.of(orEmpty(stored.codingAnswer()), secondCodingAnswer),
                assessment.codingQuestions(), timeUsed, focusLoss);
        session.removeAttribute(SESSION_KEY);
        session.removeAttribute(FOCUS_KEY);
        // Runs after the result is committed; the page polls GET /api/assessment/results/{id}/evaluation.
        gradingService.gradeInBackground(resultId, assessment);
        return new SubmissionResult(resultId, correct, questions.size(), results, timeUsed, stored.limits(), late,
                focusLoss, PointsView.of(correct, questions.size()), endedByLeaving);
    }

    @ExceptionHandler(LlmException.class)
    public ResponseEntity<?> handleLlmError(LlmException e) {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of("message", e.getMessage()));
    }

    /** Null if {@code stored} is the assessment the request is about, otherwise the error response. */
    private static ResponseEntity<?> checkActive(StoredAssessment stored, String assessmentId) {
        if (stored == null) {
            return conflict("No active assessment. Please start a new one.");
        }
        // A newer generation (refresh, another tab, Try Again) replaces the stored one; never grade against it.
        if (!stored.id().equals(assessmentId)) {
            return conflict("This assessment was replaced by a newer one (for example after a refresh "
                    + "or in another tab). Please start a new assessment.");
        }
        return null;
    }

    private static final String ENDED_BY_LEAVING = "The assessment ended because you left the page a second time.";

    /** The candidate has left the page {@link #MAX_LEAVES} times, which ends the assessment. */
    private static boolean endedByLeaving(HttpSession session, StoredAssessment stored) {
        FocusLog log = focusLog(session, stored.id());
        return log != null && log.endedAt() != null;
    }

    /** Answers arriving this long after the leave that ended the assessment are not counted. */
    private static boolean isLateAfterLeaving(HttpSession session, StoredAssessment stored, Instant now) {
        FocusLog log = focusLog(session, stored.id());
        return log != null && log.endedAt() != null && now.isAfter(log.endedAt().plus(GRACE));
    }

    /** The focus log of the assessment {@code assessmentId}, or null if there is none yet. */
    private static FocusLog focusLog(HttpSession session, String assessmentId) {
        return session.getAttribute(FOCUS_KEY) instanceof FocusLog log && log.assessmentId().equals(assessmentId)
                ? log : null;
    }

    private static String orEmpty(String text) {
        return text == null ? "" : text;
    }

    private static ResponseEntity<?> conflict(String message) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("message", message));
    }

    /** Answers arriving this late are not counted: the section's time is over. */
    private static boolean isLate(StoredAssessment stored, Instant now) {
        return now.isAfter(stored.deadline().plus(GRACE));
    }

    /** Time spent in the current section, at most its limit (the grace period doesn't count as time used). */
    private static int secondsUsed(StoredAssessment stored, Instant now) {
        long seconds = Duration.between(stored.sectionStartedAt(), now).toSeconds();
        return (int) Math.max(0, Math.min(seconds, stored.limit().toSeconds()));
    }

    /**
     * The assessment in progress. Sections are taken in order; answers of a finished section are kept here and
     * can't be changed any more.
     *
     * @param limits                every section's time limit in seconds, fixed when the assessment starts
     * @param multipleChoiceAnswers one entry per question (null: unanswered); null until that section ends
     * @param codingAnswer          the answer to the first coding question; null until its section ends (the second
     *                              one arrives with the submission)
     */
    record StoredAssessment(String id, Seniority level, SectionSeconds limits, GeneratedAssessment assessment,
                            Section section, Instant sectionStartedAt, List<Integer> multipleChoiceAnswers,
                            String codingAnswer, SectionSeconds timeUsed) implements Serializable {

        static StoredAssessment start(String id, Seniority level, SectionSeconds limits,
                                      GeneratedAssessment assessment, Instant now) {
            return new StoredAssessment(id, level, limits, assessment, Section.MULTIPLE_CHOICE, now, null, null,
                    SectionSeconds.NONE);
        }

        /** The current section's time limit. */
        Duration limit() {
            return Duration.ofSeconds(switch (section) {
                case MULTIPLE_CHOICE -> limits.multipleChoice();
                case CODING -> limits.coding();
                case SECOND_CODING -> limits.secondCoding();
            });
        }

        Instant deadline() {
            return sectionStartedAt.plus(limit());
        }

        StoredAssessment endMultipleChoice(List<Integer> answers, int seconds, Instant now) {
            int count = assessment.multipleChoiceQuestions().size();
            // ArrayList: unanswered questions are null, which List.copyOf doesn't allow.
            List<Integer> fixed = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                fixed.add(answers != null && i < answers.size() ? answers.get(i) : null);
            }
            return new StoredAssessment(id, level, limits, assessment, Section.CODING, now, fixed, codingAnswer,
                    timeUsed.withMultipleChoice(seconds));
        }

        StoredAssessment endCoding(String answer, int seconds, Instant now) {
            return new StoredAssessment(id, level, limits, assessment, Section.SECOND_CODING, now,
                    multipleChoiceAnswers, answer, timeUsed.withCoding(seconds));
        }
    }

    /**
     * When the candidate left the assessment page.
     *
     * @param awaySince when the current absence started; null while the candidate is on the page
     * @param endedAt   when the candidate left for the {@link #MAX_LEAVES}th time, which ended the assessment; null
     *                  before that
     */
    record FocusLog(String assessmentId, int timesLeft, int secondsAway, Instant awaySince, Instant endedAt)
            implements Serializable {

        static FocusLog start(String assessmentId) {
            return new FocusLog(assessmentId, 0, 0, null, null);
        }

        /** The page lost the focus. A repeated report while already away counts once. */
        FocusLog left(Instant now) {
            if (awaySince != null) {
                return this;
            }
            int times = timesLeft + 1;
            return new FocusLog(assessmentId, times, secondsAway, now,
                    endedAt == null && times >= MAX_LEAVES ? now : endedAt);
        }

        /** The candidate is back. Without an open absence there is nothing to add. */
        FocusLog back(Instant now) {
            return awaySince == null ? this
                    : new FocusLog(assessmentId, timesLeft, secondsAway + secondsSince(now), null, endedAt);
        }

        /** The totals; an absence still open at submitting counts until {@code now}. */
        FocusLoss result(Instant now) {
            return new FocusLoss(timesLeft, back(now).secondsAway());
        }

        private int secondsSince(Instant now) {
            return (int) Math.max(0, Duration.between(awaySince, now).toSeconds());
        }
    }

    /**
     * The clock of the current section.
     *
     * @param deadline  when the section ends, in epoch milliseconds (server time)
     * @param serverNow the server's time when this was sent, so the browser can correct for its own clock
     * @param limits    the time limit of every section, in seconds
     */
    public record TimingView(String section, long deadline, long serverNow, SectionSeconds limits) {
        static TimingView of(StoredAssessment stored, Instant now) {
            return new TimingView(stored.section().value(), stored.deadline().toEpochMilli(), now.toEpochMilli(),
                    stored.limits());
        }
    }

    /**
     * @param section               the section being ended: "mc" or "coding" (the first coding question)
     * @param multipleChoiceAnswers for "mc": one option index per question, null if unanswered
     * @param codingAnswer          for "coding" (and for "coding2" when ending early, see {@code end}): the code
     */
    public record AdvanceRequest(String assessmentId, String section, List<Integer> multipleChoiceAnswers,
                                 String codingAnswer) {
    }

    /** @param late the answers arrived after the section's time was over and were not counted */
    public record AdvanceResult(TimingView timing, boolean late) {
    }

    /** @param codingAnswer the answer to the second coding question, the last section */
    public record SubmissionRequest(String assessmentId, String codingAnswer) {
    }

    /** @param state "left" or "back" */
    public record FocusRequest(String assessmentId, String state) {
    }

    public record QuestionResult(Integer yourAnswer, int correctOptionIndex, boolean correct, String explanation) {
    }

    /**
     * @param late      the second coding answer arrived after its time was over and was not counted
     * @param focusLoss how often and how long the candidate left the page
     * @param points    the multiple-choice points; the coding points and the total follow from the evaluation
     */
    /** @param endedByLeaving the assessment ended because the candidate left the page {@link #MAX_LEAVES} times */
    public record SubmissionResult(Long resultId, int correctCount, int totalCount,
                                   List<QuestionResult> multipleChoiceResults, SectionSeconds timeUsed,
                                   SectionSeconds limits, boolean late, FocusLoss focusLoss, PointsView points,
                                   boolean endedByLeaving) {
    }

    /**
     * Points known at submitting (see {@link AssessmentPoints}): 4 per correct multiple-choice question.
     *
     * @param codingMax the highest points of each coding question
     */
    public record PointsView(int multipleChoice, int multipleChoiceMax, int codingMax, int max) {
        static PointsView of(int correct, int questionCount) {
            return new PointsView(AssessmentPoints.multipleChoice(correct),
                    AssessmentPoints.multipleChoiceMax(questionCount), AssessmentPoints.CODING_MAX,
                    AssessmentPoints.max(questionCount));
        }
    }

    public record AssessmentView(
            String id,
            String level,
            String levelLabel,
            List<MultipleChoiceView> multipleChoiceQuestions,
            List<CodingQuestionView> codingQuestions,
            TimingView timing
    ) {
        static AssessmentView from(String id, Seniority seniority, GeneratedAssessment a, TimingView timing) {
            List<MultipleChoiceView> mc = a.multipleChoiceQuestions().stream()
                    .map(q -> new MultipleChoiceView(q.topic(), q.scenario(), q.code(), q.question(), q.options()))
                    .toList();
            return new AssessmentView(id, seniority.value(), seniority.label(), mc,
                    a.codingQuestions().stream().map(CodingQuestionView::from).toList(), timing);
        }
    }

    public record MultipleChoiceView(String topic, String scenario, String code, String question,
                                     List<String> options) {
    }

    /** The LeetCode-style problem as the candidate sees it: never the harness, reference solution or tests. */
    public record CodingQuestionView(String title, String difficulty, String description, List<ExampleView> examples,
                                     String constraints, String starterCode, boolean hasTests) {
        static CodingQuestionView from(GeneratedAssessment.CodingQuestion q) {
            List<String> names = q.parameterNames() == null ? List.of() : q.parameterNames();
            List<ExampleView> examples = q.examples() == null ? List.of()
                    : q.examples().stream().map(e -> ExampleView.of(e, names)).toList();
            return new CodingQuestionView(q.title(), q.difficulty(), q.description(), examples, q.constraints(),
                    q.starterCode(), q.testCases() != null && !q.testCases().isEmpty());
        }
    }

    /** @param input "nums = [2,7,11,15], target = 9" when every input line has a parameter name, else the raw lines */
    public record ExampleView(String input, String output) {
        static ExampleView of(GeneratedAssessment.Example example, List<String> parameterNames) {
            List<String> lines = example.input().strip().lines().map(String::strip).toList();
            if (lines.size() != parameterNames.size()) {
                return new ExampleView(String.join("\n", lines), example.output());
            }
            List<String> pairs = new ArrayList<>();
            for (int i = 0; i < lines.size(); i++) {
                pairs.add(parameterNames.get(i) + " = " + lines.get(i));
            }
            return new ExampleView(String.join(", ", pairs), example.output());
        }
    }
}
