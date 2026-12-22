package interviewer.inw.assessment;

import interviewer.inw.grading.GradingService;
import interviewer.inw.learning.AssessmentPoints;
import interviewer.inw.learning.FocusLoss;
import interviewer.inw.learning.GradedQuestion;
import interviewer.inw.learning.LearningService;
import interviewer.inw.learning.SectionSeconds;
import interviewer.inw.user.UserService;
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
    /** Also read by practice, which refuses to start while an assessment is running. */
    public static final String SESSION_KEY = "currentAssessment";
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
    private final UserService userService;

    public AssessmentController(GenerationJobs generationJobs, LearningService learningService,
                                GradingService gradingService, Clock clock, TimeLimits timeLimits,
                                UserService userService) {
        this.generationJobs = generationJobs;
        this.learningService = learningService;
        this.gradingService = gradingService;
        this.clock = clock;
        this.timeLimits = timeLimits;
        this.userService = userService;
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
    public ResponseEntity<?> start(HttpSession session, Principal principal) {
        String jobId = (String) session.getAttribute(GenerationController.SESSION_KEY);
        GenerationJob job = generationJobs.find(jobId).orElse(null);
        if (job == null) {
            session.removeAttribute(GenerationController.SESSION_KEY);
            return GenerationController.noJob();
        }
        // Read before claiming: claiming hands the assessment out, a failure after it would lose it.
        boolean timed = userService.settings(principal.getName()).timedAssessments();
        Optional<GeneratedAssessment> assessment = generationJobs.claim(jobId);
        if (assessment.isEmpty()) {
            return conflict(switch (job.status()) {
                case FAILED -> job.message();
                case CANCELLED -> "Preparing the assessment was cancelled.";
                default -> "The assessment is not ready yet.";
            });
        }
        session.removeAttribute(GenerationController.SESSION_KEY);
        return ResponseEntity.ok(begin(session, job.level(), assessment.get(), timed));
    }

    /** A timed assessment; see {@link #begin(HttpSession, Seniority, GeneratedAssessment, boolean)}. */
    AssessmentView begin(HttpSession session, Seniority seniority, GeneratedAssessment assessment) {
        return begin(session, seniority, assessment, true);
    }

    /**
     * Puts the assessment into the session with the multiple-choice section starting now.
     *
     * @param timed whether the sections have time limits (the user's setting when the assessment starts); without
     *              them a section only ends when the candidate moves on, and the time used is still recorded
     */
    AssessmentView begin(HttpSession session, Seniority seniority, GeneratedAssessment assessment, boolean timed) {
        String id = UUID.randomUUID().toString();
        Instant now = clock.instant();
        SectionSeconds limits = timed ? timeLimits.limits(seniority) : null;
        StoredAssessment stored = StoredAssessment.start(id, seniority, limits, assessment, now);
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
     * Ends the current section (multiple choice or the code review) with its answers and starts the clock of the
     * next one.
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
        if (section == null) {
            return ResponseEntity.badRequest().body(Map.of("message", "Unknown section: " + request.section()));
        }
        if (section != stored.section()) {
            return conflict("This section has already ended. Please continue with the "
                    + stored.section().value() + " section.");
        }

        Instant now = clock.instant();
        boolean late = isLate(stored, now);
        int seconds = secondsUsed(stored, now);
        StoredAssessment updated = switch (section) {
            case MULTIPLE_CHOICE -> stored.endMultipleChoice(late ? null : request.multipleChoiceAnswers(), seconds, now);
            case CODE_REVIEW -> stored.endCodeReview(late ? "" : orEmpty(request.reviewAnswer()), seconds, now);
            case DESIGN -> null;
        };
        if (updated == null) {
            return conflict("The design question is the last section: submit the assessment to finish it.");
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
        if (stored.section() != Section.DESIGN) {
            return conflict("Finish the earlier sections before submitting.");
        }
        Instant now = clock.instant();
        boolean late = isLate(stored, now) || isLateAfterLeaving(session, stored, now);
        String designAnswer = late ? "" : orEmpty(request.designAnswer());
        SectionSeconds timeUsed = stored.timeUsed().withDesign(secondsUsed(stored, now));
        return ResponseEntity.ok(finish(stored, designAnswer, timeUsed, late, now, session, principal));
    }

    /**
     * Ends the assessment after the candidate left the page for the {@link #MAX_LEAVES}th time: the answers of the
     * current section are taken from the request, sections not reached yet stay unanswered, and everything is graded
     * as with {@link #submit}. Answers arriving more than {@link #GRACE} after that leave are not counted.
     */
    @PostMapping("/end")
    public ResponseEntity<?> end(@RequestBody EndRequest request, HttpSession session, Principal principal) {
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
                    .endCodeReview("", 0, now);
            case CODE_REVIEW -> stored.endCodeReview(late ? "" : orEmpty(request.reviewAnswer()), seconds, now);
            case DESIGN -> stored;
        };
        String designAnswer = stored.section() == Section.DESIGN && !late ? orEmpty(request.designAnswer()) : "";
        SectionSeconds timeUsed = ended.timeUsed().withDesign(stored.section() == Section.DESIGN ? seconds : 0);
        return ResponseEntity.ok(finish(ended, designAnswer, timeUsed, late, now, session, principal));
    }

    /**
     * Grades the multiple-choice answers, saves the result, starts grading the code review and design answers and
     * clears the session.
     */
    private SubmissionResult finish(StoredAssessment stored, String designAnswer, SectionSeconds timeUsed,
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
                assessment.codeReview(), orEmpty(stored.reviewAnswer()), assessment.design(), designAnswer,
                timeUsed, focusLoss);
        session.removeAttribute(SESSION_KEY);
        session.removeAttribute(FOCUS_KEY);
        // Runs after the result is committed; the page polls GET /api/assessment/results/{id}/evaluation.
        gradingService.gradeInBackground(resultId, assessment);
        return new SubmissionResult(resultId, correct, questions.size(), results, timeUsed, stored.limits(), late,
                focusLoss, PointsView.of(correct, questions.size()), endedByLeaving);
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
        return stored.timed() && now.isAfter(stored.deadline().plus(GRACE));
    }

    /**
     * Time spent in the current section, at most its limit (the grace period doesn't count as time used). Without
     * time limits it is not capped.
     */
    private static int secondsUsed(StoredAssessment stored, Instant now) {
        long seconds = Math.max(0, Duration.between(stored.sectionStartedAt(), now).toSeconds());
        if (stored.timed()) {
            seconds = Math.min(seconds, stored.limit().toSeconds());
        }
        return (int) Math.min(seconds, Integer.MAX_VALUE);
    }

    /**
     * The assessment in progress. Sections are taken in order; answers of a finished section are kept here and
     * can't be changed any more.
     *
     * @param limits                every section's time limit in seconds, fixed when the assessment starts; null for
     *                              an assessment without time limits
     * @param multipleChoiceAnswers one entry per question (null: unanswered); null until that section ends
     * @param reviewAnswer          the code review; null until its section ends (the design answer arrives with the
     *                              submission)
     */
    record StoredAssessment(String id, Seniority level, SectionSeconds limits, GeneratedAssessment assessment,
                            Section section, Instant sectionStartedAt, List<Integer> multipleChoiceAnswers,
                            String reviewAnswer, SectionSeconds timeUsed) implements Serializable {

        static StoredAssessment start(String id, Seniority level, SectionSeconds limits,
                                      GeneratedAssessment assessment, Instant now) {
            return new StoredAssessment(id, level, limits, assessment, Section.MULTIPLE_CHOICE, now, null, null,
                    SectionSeconds.NONE);
        }

        boolean timed() {
            return limits != null;
        }

        /** The current section's time limit; only for a {@link #timed()} assessment. */
        Duration limit() {
            return Duration.ofSeconds(switch (section) {
                case MULTIPLE_CHOICE -> limits.multipleChoice();
                case CODE_REVIEW -> limits.codeReview();
                case DESIGN -> limits.design();
            });
        }

        /** When the current section ends; null without time limits. */
        Instant deadline() {
            return timed() ? sectionStartedAt.plus(limit()) : null;
        }

        StoredAssessment endMultipleChoice(List<Integer> answers, int seconds, Instant now) {
            int count = assessment.multipleChoiceQuestions().size();
            // ArrayList: unanswered questions are null, which List.copyOf doesn't allow.
            List<Integer> fixed = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                fixed.add(answers != null && i < answers.size() ? answers.get(i) : null);
            }
            return new StoredAssessment(id, level, limits, assessment, Section.CODE_REVIEW, now, fixed, reviewAnswer,
                    timeUsed.withMultipleChoice(seconds));
        }

        StoredAssessment endCodeReview(String answer, int seconds, Instant now) {
            return new StoredAssessment(id, level, limits, assessment, Section.DESIGN, now,
                    multipleChoiceAnswers, answer, timeUsed.withCodeReview(seconds));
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
     * @param deadline  when the section ends, in epoch milliseconds (server time); null without time limits
     * @param serverNow the server's time when this was sent, so the browser can correct for its own clock
     * @param limits    the time limit of every section, in seconds; null without time limits
     */
    public record TimingView(String section, Long deadline, long serverNow, SectionSeconds limits) {
        static TimingView of(StoredAssessment stored, Instant now) {
            Instant deadline = stored.deadline();
            return new TimingView(stored.section().value(), deadline == null ? null : deadline.toEpochMilli(),
                    now.toEpochMilli(), stored.limits());
        }
    }

    /**
     * @param section               the section being ended: "mc" or "review"
     * @param multipleChoiceAnswers for "mc": one option index per question, null if unanswered
     * @param reviewAnswer          for "review": the candidate's review of the code
     */
    public record AdvanceRequest(String assessmentId, String section, List<Integer> multipleChoiceAnswers,
                                 String reviewAnswer) {
    }

    /** The answers of the current section when the assessment ends early (see {@code end}). */
    public record EndRequest(String assessmentId, String section, List<Integer> multipleChoiceAnswers,
                             String reviewAnswer, String designAnswer) {
    }

    /** @param late the answers arrived after the section's time was over and were not counted */
    public record AdvanceResult(TimingView timing, boolean late) {
    }

    /** @param designAnswer the answer to the design question, the last section */
    public record SubmissionRequest(String assessmentId, String designAnswer) {
    }

    /** @param state "left" or "back" */
    public record FocusRequest(String assessmentId, String state) {
    }

    public record QuestionResult(Integer yourAnswer, int correctOptionIndex, boolean correct, String explanation) {
    }

    /**
     * @param late           the design answer arrived after its time was over and was not counted
     * @param focusLoss      how often and how long the candidate left the page
     * @param points         the multiple-choice points; the other points and the total follow from the evaluation
     * @param endedByLeaving the assessment ended because the candidate left the page {@link #MAX_LEAVES} times
     */
    public record SubmissionResult(Long resultId, int correctCount, int totalCount,
                                   List<QuestionResult> multipleChoiceResults, SectionSeconds timeUsed,
                                   SectionSeconds limits, boolean late, FocusLoss focusLoss, PointsView points,
                                   boolean endedByLeaving) {
    }

    /**
     * Points known at submitting (see {@link AssessmentPoints}): 4 per correct multiple-choice question.
     *
     * @param answerMax the highest points of the code review and of the design answer
     */
    public record PointsView(int multipleChoice, int multipleChoiceMax, int answerMax, int max) {
        static PointsView of(int correct, int questionCount) {
            return new PointsView(AssessmentPoints.multipleChoice(correct),
                    AssessmentPoints.multipleChoiceMax(questionCount), AssessmentPoints.ANSWER_MAX,
                    AssessmentPoints.max(questionCount));
        }
    }

    public record AssessmentView(
            String id,
            String level,
            String levelLabel,
            List<MultipleChoiceView> multipleChoiceQuestions,
            CodeReviewView codeReview,
            DesignView design,
            TimingView timing
    ) {
        static AssessmentView from(String id, Seniority seniority, GeneratedAssessment a, TimingView timing) {
            List<MultipleChoiceView> mc = a.multipleChoiceQuestions().stream()
                    .map(q -> new MultipleChoiceView(q.topic(), q.scenario(), q.code(), q.question(), q.options()))
                    .toList();
            return new AssessmentView(id, seniority.value(), seniority.label(), mc,
                    CodeReviewView.from(a.codeReview()), DesignView.from(a.design()), timing);
        }
    }

    public record MultipleChoiceView(String topic, String scenario, String code, String question,
                                     List<String> options) {
    }

    /** The code to review as the candidate sees it: never the planted issues. */
    public record CodeReviewView(String title, String context, String code, String aiPrompt) {
        static CodeReviewView from(GeneratedAssessment.CodeReviewQuestion q) {
            // Never null, so the page needs no null check; empty hides the block.
            return new CodeReviewView(q.title(), q.context(), q.code(), q.aiPrompt() == null ? "" : q.aiPrompt());
        }
    }

    /** The design scenario as the candidate sees it: never the rubric. */
    public record DesignView(String title, String scenario, List<String> requirements) {
        static DesignView from(GeneratedAssessment.DesignQuestion q) {
            return new DesignView(q.title(), q.scenario(), List.copyOf(q.requirements()));
        }
    }
}
