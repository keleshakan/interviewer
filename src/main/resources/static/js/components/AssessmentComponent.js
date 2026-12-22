const OPTION_LETTERS = ['A', 'B', 'C', 'D'];
// The code review and design answers are graded in the background; poll for the result.
const GRADING_POLL_INTERVAL_MS = 5000;
const GRADING_POLL_TIMEOUT_MS = 15 * 60 * 1000;
// The countdown turns amber, then red, when this little time is left in a section.
const TIMER_WARNING_MS = 5 * 60 * 1000;
const TIMER_URGENT_MS = 60 * 1000;
// During a section the page checks in with the server this often. That keeps the session alive (it expires after
// 30 idle minutes, and a section can be longer) and corrects the countdown.
const CHECK_IN_INTERVAL_MS = 5 * 60 * 1000;
// Leave detection (another tab, window or application during a timed section) is OFF while the app is being tested.
// When false the page does not listen for blur/focus, shows no "you left" warning, does not call
// /api/assessment/focus or /api/assessment/end, and never ends the assessment for leaving. The code and the backend
// endpoints stay, so setting this to true switches it on again. SeniorityComponent reads it for its rules text.
const LEAVE_DETECTION_ENABLED = false;
// The first leave gets a warning; leaving this many times submits and finishes the assessment (as on the server).
const MAX_LEAVES = 2;
const SECTION_NAMES = { mc: 'multiple-choice questions', review: 'code review', design: 'design question' };
// Keys of the server's SectionSeconds record.
const TIME_KEYS = { mc: 'multipleChoice', review: 'codeReview', design: 'design' };
// The longest answer the textareas take (the grader reads up to this many characters).
const MAX_ANSWER_CHARS = 12000;
// An answer shorter than this is probably unfinished; the confirmation before moving on says so.
const SHORT_ANSWER_CHARS = 150;
const VERDICT_TEXT = { COVERED: 'Found', PARTIAL: 'Partly', MISSED: 'Missed' };
// Keyboard shortcuts for the multiple-choice options: a-d or 1-4.
const OPTION_KEYS = ['abcd', '1234'];
// Input types that take typed text; shortcuts are off while one of them has the focus.
const NON_TEXT_INPUT_TYPES = ['radio', 'checkbox', 'button', 'submit', 'reset'];

function formatSeconds(seconds) {
    const s = Math.max(0, Math.round(seconds));
    return Math.floor(s / 60) + ':' + String(s % 60).padStart(2, '0');
}

/** Whether typing into this element must not trigger keyboard shortcuts. */
function isTextTarget(el) {
    if (!el || !el.tagName) return false;
    if (el.isContentEditable) return true;
    const tag = el.tagName;
    if (tag === 'TEXTAREA' || tag === 'SELECT') return true;
    return tag === 'INPUT' && !NON_TEXT_INPUT_TYPES.includes((el.type || '').toLowerCase());
}

/**
 * What the grading found for each planted issue of the code review or each rubric point of the design question.
 * Shown once the answer is graded; before that the list is secret.
 */
const GradingItems = {
    props: { title: String, items: Array },
    template: `
        <div class="grading-items">
            <h4>{{ title }}</h4>
            <ul>
                <li v-for="(item, i) in items" :key="i" class="grading-item" :class="'verdict-' + item.verdict.toLowerCase()">
                    <div class="grading-item-head">
                        <span class="verdict-chip">{{ verdictText(item.verdict) }}</span>
                        <span v-if="item.label" class="grading-label">{{ item.label }}</span>
                        <span v-if="item.weight > 1" class="grading-weight">weight {{ item.weight }}</span>
                    </div>
                    <p>{{ item.text }}</p>
                    <p v-if="item.expected" class="grading-expected"><strong>Fix:</strong> {{ item.expected }}</p>
                    <p v-if="item.note" class="grading-note">{{ item.note }}</p>
                </li>
            </ul>
        </div>
    `,
    methods: {
        verdictText(verdict) {
            return VERDICT_TEXT[verdict] || verdict;
        }
    }
};

const AssessmentComponent = {
    components: { AppNavbar, GradingItems, ResultPanel },
    template: `
        <div class="main-app">
            <app-navbar></app-navbar>

            <main class="content">
                <div class="container assessment" v-if="level">
                    <div class="assessment-header">
                        <div>
                            <h2>Assessment</h2>
                            <p class="subtitle-text">Level: <span class="level-badge">{{ level.label }}</span></p>
                        </div>
                        <div class="header-actions">
                            <span v-if="leaveDetectionEnabled && assessment && leftCount" class="left-badge"
                                  :title="'You left the assessment ' + leftCount + (leftCount === 1 ? ' time' : ' times')">
                                ⚠ Left {{ leftCount }}×
                            </span>
                            <span v-if="timed && hasClock" class="timer" :class="timerClass" role="timer"
                                  :aria-label="'Time left for the ' + sectionName + ': ' + timerText">
                                ⏱ {{ timerText }}
                            </span>
                            <button v-if="assessment" type="button" class="btn btn-secondary btn-sm"
                                    @click="$router.push('/interview/seniority')">
                                {{ result ? 'New Assessment' : 'Exit' }}
                            </button>
                        </div>
                    </div>

                    <div class="sr-only" aria-live="assertive" aria-atomic="true">{{ liveMessage }}</div>

                    <div v-if="loading && ready" class="info-section loading-box ready-box">
                        <h3>Your assessment is ready</h3>
                        <p>10 multiple-choice questions, a code review and an architecture design question are prepared.<span v-if="!untimed"> The clock starts when you press the button.</span></p>
                        <p v-if="genStatus && genStatus.source === 'BANK'" class="generation-meta">Prepared from the question bank.</p>
                        <p v-else-if="genStatus && genStatus.source === 'MIXED'" class="generation-meta">Partly prepared from the question bank.</p>
                        <p v-if="untimed"><strong>No time limits:</strong> they are turned off in Settings. The time you take is still recorded.</p>
                        <div v-else-if="levelMinutes">
                            <p><strong>Time limits:</strong> {{ levelMinutes.total }} minutes in total.</p>
                            <ul class="rules-list">
                                <li>Multiple-choice questions: {{ levelMinutes.mc }} minutes</li>
                                <li>Code review: {{ levelMinutes.review }} minutes</li>
                                <li>Design question: {{ levelMinutes.design }} minutes</li>
                            </ul>
                        </div>
                        <ul class="rules-list">
                            <li v-if="!untimed">The clock keeps running once a part has started. Time is not given back.</li>
                            <li v-if="leaveDetectionEnabled">Stay on this tab: the first time you leave you get a warning, the second time the assessment ends.</li>
                            <li>Work on your own. Don't use other websites, AI assistants or an IDE.</li>
                            <li>Don't reload or close the page. Your answers would be lost.</li>
                        </ul>
                        <div v-if="startError" class="alert alert-error" role="alert"><span class="alert-icon">⚠️</span>{{ startError }}</div>
                        <div class="page-actions">
                            <button type="button" class="btn btn-secondary" :disabled="cancelling || starting" @click="cancelGeneration">Cancel</button>
                            <button type="button" ref="startButton" class="btn btn-primary btn-inline" :disabled="starting || cancelling" @click="startAssessment">
                                {{ starting ? 'Starting…' : 'Start assessment' }}
                            </button>
                        </div>
                    </div>

                    <div v-else-if="loading" class="info-section loading-box">
                        <div class="spinner"></div>
                        <h3>Generating your assessment…</h3>
                        <div v-if="genStatus" class="generation-status">
                            <p aria-live="polite" aria-atomic="true"><strong>{{ genStageText }}</strong></p>
                            <p class="generation-meta">Elapsed {{ genElapsed }}<span v-if="genStatus.typicalSeconds"> · usually about {{ genTypical }}</span></p>
                            <p v-if="genStatus.modelBusy" class="generation-meta">Another request is being processed first; this may take a little longer.</p>
                        </div>
                        <p>The AI is writing 10 multiple-choice questions, a code review and a design question. This usually takes a minute or two.</p>
                        <p v-if="levelMinutes && !untimed">Once it's ready you'll have {{ levelMinutes.total }} minutes: {{ levelMinutes.mc }} for the multiple-choice
                            questions, {{ levelMinutes.review }} for the code review and {{ levelMinutes.design }} for the design question.
                            The clock starts when you press Start.</p>
                        <button class="btn btn-secondary" :disabled="cancelling" @click="cancelGeneration">Cancel</button>
                    </div>

                    <div v-else-if="error" class="info-section">
                        <div class="alert alert-error"><span class="alert-icon">⚠️</span>{{ error }}</div>
                        <div class="page-actions">
                            <button class="btn btn-secondary" @click="$router.push('/interview/seniority')">Change Level</button>
                            <button v-if="conflict" class="btn btn-primary btn-inline" :disabled="cancelling" @click="replaceGeneration">Cancel it and start {{ level.label }}</button>
                            <button v-else class="btn btn-primary btn-inline" @click="loadAssessment">Try Again</button>
                        </div>
                    </div>

                    <template v-else-if="assessment">
                        <nav class="stepper" aria-label="Assessment sections">
                            <button v-for="(step, si) in steps" :key="step.key" type="button" class="step"
                                    :class="{ active: section === step.key, done: step.done }"
                                    :aria-label="step.label + ': ' + step.meta"
                                    :aria-current="section === step.key ? 'step' : null"
                                    :disabled="!step.enabled" @click="openSection(step.key)">
                                <span class="step-circle">{{ step.done ? '✓' : si + 1 }}</span>
                                <span class="step-text">
                                    <span class="step-label">{{ step.label }}</span>
                                    <span class="step-meta">{{ step.meta }}</span>
                                </span>
                            </button>
                        </nav>

                        <div v-if="timeUpNote" class="alert alert-warning"><span class="alert-icon">⏱</span>{{ timeUpNote }}</div>
                        <div v-if="endedByLeaving" class="alert alert-error"><span class="alert-icon">🚪</span>You left the
                            assessment a second time, so it was submitted and finished with the answers you had given.</div>
                        <div v-if="endingForLeaving" class="alert alert-warning"><span class="alert-icon">⏳</span>You left the
                            assessment a second time: submitting your answers…</div>
                        <div v-if="endError" class="alert alert-error"><span class="alert-icon">⚠️</span>{{ endError }}
                            <button type="button" class="btn btn-secondary btn-inline" @click="endForLeaving">Try again</button></div>
                        <div v-if="checkInError" class="alert alert-error"><span class="alert-icon">⚠️</span>{{ checkInError }}</div>

                        <section v-if="section === 'mc'" class="info-section">
                            <nav class="question-nav" aria-label="Questions">
                                <button v-for="(q, i) in questions" :key="i" type="button" class="question-dot"
                                        :class="dotClass(i)" :disabled="!canOpenQuestion(i)" @click="openQuestion(i)"
                                        :aria-label="dotLabel(i)" :aria-current="i === mcIndex ? 'step' : null">
                                    {{ i + 1 }}
                                </button>
                            </nav>

                            <div class="question-header">
                                <span class="question-count">Question {{ mcIndex + 1 }} of {{ questions.length }}</span>
                                <span class="topic-chip">{{ currentQuestion.topic }}</span>
                            </div>
                            <p v-if="currentQuestion.scenario" class="scenario">{{ currentQuestion.scenario }}</p>
                            <pre v-if="currentQuestion.code" class="code-snippet"><code>{{ currentQuestion.code }}</code></pre>
                            <p class="question-text">{{ currentQuestion.question }}</p>

                            <div role="radiogroup">
                                <label v-for="(option, oi) in currentQuestion.options" :key="mcIndex + '-' + oi"
                                       class="option" :class="optionClass(oi)">
                                    <input type="radio" :name="'q' + mcIndex" :value="oi" v-model="mcAnswers[mcIndex]" :disabled="!!result">
                                    <span class="option-letter">{{ letters[oi] }}</span>
                                    <span class="option-text">{{ option }}</span>
                                </label>
                            </div>

                            <div v-if="result" class="feedback" :class="currentResult.correct ? 'feedback-correct' : 'feedback-wrong'">
                                <strong>{{ currentResult.correct ? 'Correct' : 'Incorrect — the correct answer is ' + letters[currentResult.correctOptionIndex] }}</strong>
                                <p>{{ currentResult.explanation }}</p>
                            </div>

                            <div v-if="confirmingAdvance" class="submit-confirm">
                                <p class="confirm-title">Move on to the code review?</p>
                                <p>You can't come back to the multiple-choice questions. Their unused time doesn't carry over.</p>
                                <div v-if="advanceError" class="alert alert-error"><span class="alert-icon">⚠️</span>{{ advanceError }}</div>
                                <div class="page-footer">
                                    <button type="button" class="btn btn-secondary" :disabled="advancing"
                                            @click="confirmingAdvance = false">Cancel</button>
                                    <button ref="advanceConfirm" type="button" class="btn btn-primary btn-inline" :disabled="advancing"
                                            @click="advanceSection">{{ advancing ? 'Saving…' : 'Yes, continue' }}</button>
                                </div>
                            </div>

                            <div v-else class="page-footer">
                                <button type="button" class="btn btn-secondary" :disabled="mcIndex === 0"
                                        @click="openQuestion(mcIndex - 1)">← Back</button>
                                <span class="footer-hint">
                                    <span v-if="!result && !isAnswered(mcIndex)" class="footer-hint-line">Select an answer to continue</span>
                                    <span v-if="!result" class="footer-hint-line"><kbd>A</kbd>–<kbd>D</kbd> or <kbd>1</kbd>–<kbd>4</kbd>
                                        to choose, <kbd>Enter</kbd> for next</span>
                                    <span v-else class="footer-hint-line"><kbd>Enter</kbd> for next</span>
                                </span>
                                <button type="button" class="btn btn-primary btn-inline"
                                        :disabled="!result && !isAnswered(mcIndex)" @click="nextFromQuestion">
                                    {{ mcIndex < questions.length - 1 ? 'Next →' : 'Continue to Code Review →' }}
                                </button>
                            </div>
                        </section>

                        <section v-if="section === 'review'" class="info-section">
                            <div class="question-header">
                                <span class="question-count">Code review</span>
                            </div>
                            <h3 class="open-title">{{ codeReview.title }}</h3>
                            <p class="prewrap scenario">{{ codeReview.context }}</p>
                            <div v-if="codeReview.aiPrompt" class="ai-prompt-block">
                                <p id="ai-prompt-label" class="label">The developer asked the AI assistant:</p>
                                <p class="prewrap ai-prompt" aria-labelledby="ai-prompt-label">{{ codeReview.aiPrompt }}</p>
                                <p class="editor-hint">The code below is the AI's answer. Review it as you would a pull request.</p>
                            </div>
                            <pre class="code-snippet code-numbered" aria-label="Code to review, with line numbers"><code><span v-for="(line, li) in reviewLines" :key="li" class="code-line"><span class="line-no" aria-hidden="true">{{ li + 1 }}</span>{{ line || ' ' }}</span></code></pre>

                            <label class="label" for="review-answer">Your review</label>
                            <p v-if="!result" id="review-hint" class="editor-hint">
                                List the problems you find. For each one say where it is (method or line), why it is a
                                problem and how you would fix it. Bugs, security, performance, concurrency and design
                                problems all count. Plain text.
                            </p>
                            <textarea id="review-answer" class="answer-textarea" v-model="reviewAnswer" rows="14"
                                      :readonly="!!result" :maxlength="maxAnswerChars"
                                      :aria-describedby="result ? null : 'review-hint review-count'"></textarea>
                            <p v-if="!result" id="review-count" class="answer-count">{{ reviewAnswer.length }} / {{ maxAnswerChars }} characters</p>
                            <grading-items v-if="result && partItems('review').length" title="The planted issues"
                                           :items="partItems('review')"></grading-items>
                            <p v-else-if="result" class="evaluation-note">{{ hiddenUntilGraded('review') }}</p>

                            <div v-if="confirmingAdvance" class="submit-confirm">
                                <p class="confirm-title">Move on to the design question?</p>
                                <p>You can't come back to the code review. Its unused time doesn't carry over.</p>
                                <ul v-if="shortAnswerWarning(reviewAnswer, 'review')" class="confirm-warnings">
                                    <li>{{ shortAnswerWarning(reviewAnswer, 'review') }}</li>
                                </ul>
                                <div v-if="advanceError" class="alert alert-error"><span class="alert-icon">⚠️</span>{{ advanceError }}</div>
                                <div class="page-footer">
                                    <button type="button" class="btn btn-secondary" :disabled="advancing"
                                            @click="confirmingAdvance = false">Cancel</button>
                                    <button ref="advanceConfirm" type="button" class="btn btn-primary btn-inline" :disabled="advancing"
                                            @click="advanceSection">{{ advancing ? 'Saving…' : 'Yes, continue' }}</button>
                                </div>
                            </div>

                            <div v-else class="page-footer">
                                <button v-if="result" type="button" class="btn btn-secondary"
                                        @click="openQuestion(questions.length - 1)">← Back to Questions</button>
                                <span v-else></span>
                                <button type="button" class="btn btn-primary btn-inline"
                                        @click="result ? openSection('design') : confirmingAdvance = true">Continue to Design →</button>
                            </div>
                        </section>

                        <section v-if="section === 'design'" class="info-section">
                            <div class="question-header">
                                <span class="question-count">Architecture design</span>
                            </div>
                            <h3 class="open-title">{{ design.title }}</h3>
                            <p class="prewrap scenario">{{ design.scenario }}</p>
                            <p class="label">Requirements</p>
                            <ul class="requirements-list">
                                <li v-for="(requirement, ri) in design.requirements" :key="ri">{{ requirement }}</li>
                            </ul>

                            <label class="label" for="design-answer">Your design</label>
                            <p v-if="!result" id="design-hint" class="editor-hint">
                                Describe the main components and how they talk to each other, the data model and
                                storage, and how the design meets each requirement. Name the trade-offs you make and
                                why. Plain text; headings and lists are fine.
                            </p>
                            <textarea id="design-answer" class="answer-textarea" v-model="designAnswer" rows="16"
                                      :readonly="!!result" :maxlength="maxAnswerChars"
                                      :aria-describedby="result ? null : 'design-hint design-count'"></textarea>
                            <p v-if="!result" id="design-count" class="answer-count">{{ designAnswer.length }} / {{ maxAnswerChars }} characters</p>
                            <grading-items v-if="result && partItems('design').length" title="What a strong answer covers"
                                           :items="partItems('design')"></grading-items>
                            <p v-else-if="result" class="evaluation-note">{{ hiddenUntilGraded('design') }}</p>

                            <div v-if="confirmingSubmit" class="submit-confirm">
                                <p class="confirm-title">Submit your assessment?</p>
                                <p>You won't be able to change your answers afterwards.</p>
                                <ul v-if="submitWarnings.length" class="confirm-warnings">
                                    <li v-for="warning in submitWarnings" :key="warning">{{ warning }}</li>
                                </ul>
                                <div v-if="submitError" class="alert alert-error"><span class="alert-icon">⚠️</span>{{ submitError }}</div>
                                <div class="page-footer">
                                    <button type="button" class="btn btn-secondary" :disabled="submitting"
                                            @click="confirmingSubmit = false">Cancel</button>
                                    <button type="button" class="btn btn-primary btn-inline" :disabled="submitting" @click="submit">
                                        {{ submitting ? 'Submitting…' : 'Yes, submit' }}
                                    </button>
                                </div>
                            </div>

                            <div v-else class="page-footer">
                                <button v-if="result" type="button" class="btn btn-secondary" @click="openSection('review')">← Back to Code Review</button>
                                <span v-else></span>
                                <button v-if="result" type="button" class="btn btn-primary btn-inline"
                                        @click="openSection('result')">View Result →</button>
                                <button v-else type="button" class="btn btn-primary btn-inline"
                                        @click="confirmingSubmit = true">Submit Assessment</button>
                            </div>
                        </section>

                        <section v-if="section === 'result'" class="info-section result-section">
                            <p class="score">{{ shownPoints }}<span class="score-max"> / {{ result.points.max }}</span></p>
                            <p>{{ pointsNote }}</p>
                            <p class="points-breakdown">
                                Multiple choice: <strong>{{ result.points.multipleChoice }} / {{ result.points.multipleChoiceMax }}</strong>
                                ({{ result.correctCount }} of {{ result.totalCount }} correct, {{ pointsPerQuestion }} points each)
                                <template v-for="part in evaluationParts" :key="part.key">
                                    · {{ part.label }}: <strong>{{ partPointsText(part) }}</strong>
                                </template>
                            </p>
                            <p v-if="timeUsedText('mc')" class="time-used">Multiple choice time used: {{ timeUsedText('mc') }}</p>

                            <div class="result-grid">
                                <button v-for="(r, i) in result.multipleChoiceResults" :key="i" type="button"
                                        class="result-item" :class="r.correct ? 'result-correct' : 'result-wrong'"
                                        @click="openQuestion(i)">
                                    <span class="result-icon">{{ r.correct ? '✓' : '✗' }}</span>
                                    <span class="result-name">Question {{ i + 1 }}</span>
                                    <span class="result-topic">{{ questions[i].topic }}</span>
                                </button>
                            </div>

                            <div class="evaluation-grid">
                                <div v-for="part in evaluationParts" :key="part.key" class="evaluation-card">
                                    <div class="evaluation-head">
                                        <h3>{{ part.label }}</h3>
                                        <span v-if="part.state === 'done'" class="evaluation-score">
                                            {{ part.data.points }}<span class="evaluation-max">/{{ part.data.maxPoints }}</span>
                                        </span>
                                    </div>
                                    <p v-if="timeUsedText(part.key)" class="time-used">Time used: {{ timeUsedText(part.key) }}</p>
                                    <div v-if="part.state === 'pending'" class="evaluation-pending">
                                        <span class="spinner spinner-sm"></span>
                                        <p>Grading… this can take a moment.</p>
                                    </div>
                                    <p v-else-if="part.state === 'slow'" class="evaluation-note">
                                        Grading is taking longer than usual. Your grade will be saved when it finishes.
                                    </p>
                                    <p v-else-if="part.state === 'failed'" class="evaluation-note">
                                        This part could not be graded automatically.
                                    </p>
                                    <template v-else>
                                        <p v-if="part.data.items && part.data.items.length" class="evaluation-meta">
                                            {{ coverageText(part) }}
                                        </p>
                                        <p v-if="part.data.feedback" class="evaluation-feedback">{{ part.data.feedback }}</p>
                                    </template>
                                    <button v-if="part.state === 'done' || part.state === 'failed'" type="button"
                                            class="btn btn-secondary btn-sm evaluation-solution-btn"
                                            @click="openResultPanel(part.key, $event)">{{ part.key === 'review' ? 'See the review details' : 'See the design details' }}</button>
                                </div>
                            </div>

                            <p>Your results were saved. <router-link to="/learn" class="link">See feedback by topic in Learn from Mistakes →</router-link></p>

                            <div class="page-footer">
                                <button type="button" class="btn btn-secondary" @click="openQuestion(0)">Review Answers</button>
                                <button type="button" class="btn btn-primary btn-inline"
                                        @click="$router.push('/interview/seniority')">New Assessment</button>
                            </div>
                        </section>
                    </template>

                    <result-panel v-if="resultPanelKey && result" :result-id="result.resultId"
                                  :initial-key="resultPanelKey" :parts-state="partsState" :cached="panelParts"
                                  @loaded="onPanelLoaded" @close="closeResultPanel"></result-panel>

                    <div v-if="awayWarning" class="focus-warning-backdrop">
                        <div class="focus-warning" role="alertdialog" aria-modal="true"
                             aria-labelledby="focus-warning-title" aria-describedby="focus-warning-text">
                            <h3 id="focus-warning-title">⚠️ You left the assessment</h3>
                            <p id="focus-warning-text">You switched to another tab or application for {{ awayWarning.duration }}.
                                The clock kept running while you were away.</p>
                            <p><strong>This is your only warning.</strong> If you leave the assessment again, it will be
                                submitted and finished at once, with the answers you have given so far.</p>
                            <button ref="awayOk" type="button" class="btn btn-primary" @click="awayWarning = null">
                                Back to the assessment
                            </button>
                        </div>
                    </div>
                </div>
            </main>
        </div>
    `,
    data() {
        return {
            letters: OPTION_LETTERS,
            loading: false,
            error: '',
            assessment: null,
            section: 'mc',
            mcIndex: 0,
            mcAnswers: [],
            maxAnswerChars: MAX_ANSWER_CHARS,
            reviewAnswer: '',
            designAnswer: '',
            confirmingSubmit: false,
            submitting: false,
            submitError: '',
            result: null,
            evaluation: null,
            // The result panel: which part it opened on (null = closed) and the parts loaded for this result.
            resultPanelKey: null,
            panelParts: {},
            pollTimer: null,
            genTimer: null,
            destroyed: false,
            conflict: false,
            // The questions are generated (job DONE) and wait for the candidate to press Start.
            ready: false,
            starting: false,
            startError: '',
            genStatus: null,
            cancelling: false,
            pollId: 0,
            pollTimedOut: false,
            // The current section's clock, from the server: { section, deadline, serverNow, limits }.
            timing: null,
            // Server time minus browser time, so a wrong browser clock doesn't change the time left.
            clockOffset: 0,
            now: Date.now(),
            tickTimer: null,
            confirmingAdvance: false,
            advancing: false,
            advanceError: '',
            timeUpNote: '',
            // When the page last heard the server's clock (see checkIn).
            lastCheckInAt: 0,
            checkInError: '',
            // Every level's limits, for the text shown while generating (see loadTimeLimits).
            timeLimits: null,
            // The user turned time limits off in Settings (the server decides when the assessment starts).
            untimed: false,
            // Leaving the page during a timed section (another tab, window or application): see onFocusLost.
            leftCount: 0,
            away: false,
            awayStartedAt: 0,
            // { duration } while the "you left" warning is shown.
            awayWarning: null,
            // True while the page itself shows a browser dialog, which also takes the focus away.
            ownDialogOpen: false,
            // Focus reports to the server, sent one after another so "back" never overtakes "left".
            focusReports: Promise.resolve(),
            // The second leave is ending the assessment (see endForLeaving).
            endingForLeaving: false,
            endError: '',
            // Read out by screen readers (assertive live region): the 5-minute and 1-minute time warnings.
            liveMessage: '',
            // Which time warnings were already given in the current section.
            timeWarnings: { warning: false, urgent: false }
        };
    },
    watch: {
        confirmingAdvance(open) {
            if (open) this.$nextTick(() => this.$refs.advanceConfirm && this.$refs.advanceConfirm.focus());
        }
    },
    computed: {
        leaveDetectionEnabled() {
            return LEAVE_DETECTION_ENABLED;
        },
        level() {
            return SENIORITY_LEVELS.find(l => l.value === this.$route.query.level) || null;
        },
        genStageText() {
            const g = this.genStatus;
            if (!g) return '';
            if (g.status === 'QUEUED') return g.queuePosition ? `Waiting in queue, position ${g.queuePosition}` : 'Waiting in queue';
            return g.stageLabel || 'Working…';
        },
        genElapsed() {
            return formatSeconds(this.genStatus ? this.genStatus.elapsedSeconds : 0);
        },
        genTypical() {
            return Math.max(1, Math.round(this.genStatus.typicalSeconds / 60)) + ' min';
        },
        levelMinutes() {
            return limitMinutes(this.timeLimits, this.level.value);
        },
        /** The section has a deadline; without time limits the server sends none. */
        hasClock() {
            return !!this.timing && this.timing.deadline != null;
        },
        timed() {
            return this.inProgress && !!this.timing;
        },
        remainingMs() {
            return this.hasClock ? Math.max(0, this.timing.deadline - (this.now + this.clockOffset)) : Infinity;
        },
        timerText() {
            return formatSeconds(Math.ceil(this.remainingMs / 1000));
        },
        timerClass() {
            return {
                'timer-urgent': this.remainingMs <= TIMER_URGENT_MS,
                'timer-warning': this.remainingMs > TIMER_URGENT_MS && this.remainingMs <= TIMER_WARNING_MS
            };
        },
        sectionName() {
            return this.timing ? SECTION_NAMES[this.timing.section] : '';
        },
        questions() {
            return this.assessment.multipleChoiceQuestions;
        },
        currentQuestion() {
            return this.questions[this.mcIndex];
        },
        currentResult() {
            return this.result.multipleChoiceResults[this.mcIndex];
        },
        answeredCount() {
            return this.mcAnswers.filter(a => a !== null).length;
        },
        allAnswered() {
            return this.answeredCount === this.questions.length;
        },
        firstUnanswered() {
            const index = this.mcAnswers.indexOf(null);
            return index === -1 ? this.questions.length - 1 : index;
        },
        codeReview() {
            return this.assessment.codeReview;
        },
        reviewLines() {
            return (this.codeReview.code || '').split('\n');
        },
        design() {
            return this.assessment.design;
        },
        /** The total out of 100 from the server; null while an answer is graded or if one could not be. */
        totalPoints() {
            return this.evaluation && this.evaluation.totalPoints != null ? this.evaluation.totalPoints : null;
        },
        anyGradingFailed() {
            return this.evaluationParts.some(part => part.state === 'failed');
        },
        /** The total once known; until then the multiple-choice points plus the answers graded so far. */
        shownPoints() {
            if (this.totalPoints != null) return this.totalPoints;
            return this.evaluationParts.filter(part => part.state === 'done')
                .reduce((sum, part) => sum + part.data.points, this.result.points.multipleChoice);
        },
        pointsNote() {
            if (this.totalPoints != null) return 'points in total';
            if (this.anyGradingFailed) {
                return 'points so far. An answer could not be graded, so there is no total.';
            }
            return `points so far. The code review and design answers (up to ${this.result.points.answerMax} points each) are still being graded.`;
        },
        pointsPerQuestion() {
            return this.result.totalCount ? this.result.points.multipleChoiceMax / this.result.totalCount : 0;
        },
        inProgress() {
            return !!this.assessment && !this.result;
        },
        endedByLeaving() {
            return !!this.result && !!this.result.endedByLeaving;
        },
        /** The state of each graded part, for the result panel. */
        partsState() {
            const state = {};
            this.evaluationParts.forEach(part => { state[part.key] = part.state; });
            return state;
        },
        evaluationParts() {
            return [
                { key: 'review', label: 'Code Review' },
                { key: 'design', label: 'Design' }
            ].map(part => {
                // undefined: not loaded yet; null: the server has no grading for this part.
                const data = this.evaluation ? (this.evaluation.parts.find(p => p.key === part.key) || null) : undefined;
                let state;
                if (data === null || (data && data.status === 'FAILED')) {
                    state = 'failed';
                } else if (data && data.status === 'DONE') {
                    state = 'done';
                } else {
                    state = this.pollTimedOut ? 'slow' : 'pending';
                }
                return { ...part, data, state };
            });
        },
        gradingFinished() {
            return this.evaluationParts.every(part => part.state === 'done' || part.state === 'failed');
        },
        steps() {
            const review = !!this.result;
            // While the assessment runs, only the current section can be opened: finished ones are locked.
            const open = key => review || (this.timing && this.timing.section === key);
            const limit = key => this.hasClock ? ' · ' + Math.round(this.timing.limits[TIME_KEYS[key]] / 60) + ' min' : '';
            const steps = [
                {
                    key: 'mc', label: 'Multiple Choice', enabled: open('mc'), done: this.allAnswered,
                    meta: review ? `${this.result.points.multipleChoice}/${this.result.points.multipleChoiceMax} points`
                        : `${this.answeredCount}/${this.questions.length} answered` + limit('mc')
                },
                ...this.evaluationParts.map(part => ({
                    key: part.key, label: part.label, enabled: open(part.key), done: this.answered(part.key),
                    meta: review ? this.gradeMeta(part)
                        : (this.answered(part.key) ? 'Answered' : 'Not answered') + limit(part.key)
                }))
            ];
            if (review) {
                const total = this.totalPoints != null ? `${this.totalPoints}/${this.result.points.max} points`
                    : this.anyGradingFailed ? 'No total' : 'Grading…';
                steps.push({ key: 'result', label: 'Result', enabled: true, done: false, meta: total });
            }
            return steps;
        },
        submitWarnings() {
            const warning = this.shortAnswerWarning(this.designAnswer, 'design');
            return warning ? [warning] : [];
        }
    },
    methods: {
        async loadAssessment() {
            this.loading = true;
            this.error = '';
            this.assessment = null;
            this.result = null;
            this.stopPolling();
            this.stopTicking();
            this.timing = null;
            this.timeUpNote = '';
            this.checkInError = '';
            this.evaluation = null;
            this.resetResultPanel();
            this.reviewAnswer = '';
            this.designAnswer = '';
            this.section = 'mc';
            this.mcIndex = 0;
            this.confirmingSubmit = false;
            this.submitError = '';
            this.confirmingAdvance = false;
            this.advanceError = '';
            this.leftCount = 0;
            this.away = false;
            this.awayWarning = null;
            this.focusReports = Promise.resolve();
            this.endingForLeaving = false;
            this.endError = '';
            this.liveMessage = '';
            this.genStatus = null;
            this.cancelling = false;
            this.conflict = false;
            this.ready = false;
            this.starting = false;
            this.startError = '';
            this.stopGeneration();
            try {
                // The server resumes a same-level job (200) or starts a new one (202).
                const response = await fetch('/api/assessment/generation?level=' + encodeURIComponent(this.level.value), {
                    method: 'POST',
                    credentials: 'include'
                });
                if (this.handleUnauthorized(response)) return;
                const data = await response.json().catch(() => ({}));
                if (this.destroyed) return;
                if (!response.ok) {
                    this.error = data.message || 'Could not prepare the assessment.';
                    this.conflict = response.status === 409;
                    this.loading = false;
                    return;
                }
                this.onGenerationStatus(data);
            } catch (e) {
                console.error('Assessment error:', e);
                this.error = 'Could not reach the server. Please try again.';
                this.loading = false;
            }
        },
        onGenerationStatus(status) {
            if (this.destroyed) return;
            this.genStatus = status;
            if (status.status === 'DONE') {
                // Stop polling and wait for the candidate: the clock starts only when they press Start.
                this.stopGeneration();
                this.ready = true;
                this.startError = '';
                this.liveMessage = 'Your assessment is ready';
                this.$nextTick(() => this.$refs.startButton && this.$refs.startButton.focus());
            } else if (status.status === 'FAILED' || status.status === 'CANCELLED') {
                this.error = status.message || (status.status === 'CANCELLED'
                    ? 'The assessment preparation was cancelled.' : 'Could not generate the assessment.');
                this.loading = false;
            } else {
                this.genTimer = setTimeout(() => this.pollGeneration(), 2000);
            }
        },
        async pollGeneration() {
            this.genTimer = null;
            try {
                const response = await fetch('/api/assessment/generation', { credentials: 'include' });
                if (this.destroyed) return;
                if (this.handleUnauthorized(response)) return;
                const data = await response.json().catch(() => ({}));
                if (this.destroyed) return;
                if (!response.ok) {
                    this.error = data.message || 'Could not check the assessment progress.';
                    this.loading = false;
                    return;
                }
                this.onGenerationStatus(data);
            } catch (e) {
                // A network hiccup: keep polling.
                console.error('Generation status error:', e);
                if (this.destroyed) return;
                this.genTimer = setTimeout(() => this.pollGeneration(), 2000);
            }
        },
        async startAssessment() {
            if (this.destroyed || this.starting) return;
            this.starting = true;
            this.startError = '';
            try {
                const response = await fetch('/api/assessment/start', { method: 'POST', credentials: 'include' });
                if (this.handleUnauthorized(response)) return;
                const data = await response.json().catch(() => ({}));
                if (!response.ok) {
                    this.startError = data.message || 'Could not start the assessment.';
                    return;
                }
                this.ready = false;
                this.loading = false;
                this.assessment = data;
                this.mcAnswers = data.multipleChoiceQuestions.map(() => null);
                this.reviewAnswer = '';
                this.designAnswer = '';
                this.applyTiming(data.timing);
            } catch (e) {
                console.error('Assessment start error:', e);
                this.startError = 'Could not reach the server. Please try again.';
            } finally {
                this.starting = false;
            }
        },
        async replaceGeneration() {
            this.cancelling = true;
            try {
                const response = await fetch('/api/assessment/generation', { method: 'DELETE', credentials: 'include' });
                if (this.handleUnauthorized(response)) return;
            } catch (e) {
                console.error('Cancel error:', e);
            }
            this.cancelling = false;
            this.loadAssessment();
        },
        async cancelGeneration() {
            this.cancelling = true;
            this.stopGeneration();
            try {
                const response = await fetch('/api/assessment/generation', { method: 'DELETE', credentials: 'include' });
                if (this.handleUnauthorized(response)) return;
            } catch (e) {
                console.error('Cancel error:', e);
            }
            this.$router.push('/interview/seniority');
        },
        stopGeneration() {
            clearTimeout(this.genTimer);
            this.genTimer = null;
        },
        /** @param auto true when the time ran out (a click passes an event instead) */
        async submit(auto) {
            if (this.endingForLeaving) return;
            this.submitting = true;
            this.submitError = '';
            if (auto !== true) this.timeUpNote = '';
            try {
                // The multiple-choice answers and the review were saved when their sections ended.
                const response = await fetch('/api/assessment/submit', {
                    method: 'POST',
                    headers: { 'Content-Type': 'application/json' },
                    credentials: 'include',
                    body: JSON.stringify({
                        assessmentId: this.assessment.id,
                        designAnswer: this.designAnswer
                    })
                });
                if (this.handleUnauthorized(response)) return;
                const data = await response.json();
                if (!response.ok) {
                    this.submitError = data.message || 'Could not submit the assessment.';
                    // An automatic submit stops retrying; show the error and let the user submit again.
                    this.confirmingSubmit = true;
                    this.stopTicking();
                    return;
                }
                this.stopTicking();
                if (data.late) {
                    this.timeUpNote = 'Time ran out before your design answer reached the server, so it was not counted.';
                }
                this.result = data;
                this.openSection('result');
                this.startPolling();
            } catch (e) {
                console.error('Submit error:', e);
                this.submitError = 'Could not reach the server. Please try again.';
                this.confirmingSubmit = true;
                this.stopTicking();
            } finally {
                this.submitting = false;
            }
        },
        /**
         * Ends the current section (multiple choice or the code review) and opens the next one; it can't be
         * reopened.
         * @param auto true when the time ran out (a click passes an event instead)
         */
        async advanceSection(auto) {
            if (this.endingForLeaving) return;
            const current = this.timing.section;
            this.advancing = true;
            this.advanceError = '';
            if (auto !== true) this.timeUpNote = '';
            try {
                const response = await fetch('/api/assessment/advance', {
                    method: 'POST',
                    headers: { 'Content-Type': 'application/json' },
                    credentials: 'include',
                    body: JSON.stringify({
                        assessmentId: this.assessment.id,
                        section: current,
                        multipleChoiceAnswers: current === 'mc' ? this.mcAnswers : null,
                        reviewAnswer: current === 'review' ? this.reviewAnswer : null
                    })
                });
                if (this.handleUnauthorized(response)) return;
                const data = await response.json();
                if (!response.ok) {
                    this.advanceError = data.message || 'Could not save your answers.';
                    // An automatic advance stops retrying; show the error and let the user try again.
                    this.confirmingAdvance = true;
                    this.stopTicking();
                    return;
                }
                if (data.late) {
                    this.timeUpNote = `Time ran out before your answers to the ${SECTION_NAMES[current]} reached the server, so they were not counted.`;
                }
                this.applyTiming(data.timing);
                this.openSection(data.timing.section);
            } catch (e) {
                console.error('Advance error:', e);
                this.advanceError = 'Could not reach the server. Please try again.';
                this.confirmingAdvance = true;
                this.stopTicking();
            } finally {
                this.advancing = false;
            }
        },
        applyTiming(timing) {
            if (!this.timing || this.timing.section !== timing.section) {
                this.timeWarnings = { warning: false, urgent: false };
            }
            this.timing = timing;
            this.clockOffset = timing.serverNow - Date.now();
            this.now = Date.now();
            this.lastCheckInAt = Date.now();
            this.startTicking();
        },
        /** Asks the server for the current section's clock: keeps the session alive and corrects the countdown. */
        async checkIn() {
            this.lastCheckInAt = Date.now();
            const section = this.timing.section;
            try {
                const response = await fetch('/api/assessment/timing?assessmentId=' + encodeURIComponent(this.assessment.id), {
                    credentials: 'include'
                });
                if (this.handleUnauthorized(response)) return;
                const data = await response.json();
                // The section may have ended while the request was running; its answer is then out of date.
                if (!this.timed || this.timing.section !== section) return;
                if (!response.ok) {
                    this.checkInError = data.message || 'This assessment is no longer active. Please start a new one.';
                    this.stopTicking();
                    return;
                }
                if (data.section === section) {
                    this.timing = data;
                    this.clockOffset = data.serverNow - Date.now();
                }
            } catch (e) {
                // A network hiccup: the next check-in tries again.
                console.error('Check-in error:', e);
            }
        },
        startTicking() {
            if (!this.tickTimer) {
                this.tickTimer = setInterval(this.tick, 1000);
            }
        },
        stopTicking() {
            clearInterval(this.tickTimer);
            this.tickTimer = null;
        },
        tick() {
            this.now = Date.now();
            if (!this.timed || this.advancing || this.submitting) return;
            // Without time limits nothing ends by itself, but the check-ins still keep the session alive.
            if (this.hasClock) {
                if (this.remainingMs === 0) {
                    this.timeUp();
                    return;
                }
                this.announceTimeLeft();
            }
            if (this.now - this.lastCheckInAt >= CHECK_IN_INTERVAL_MS) {
                this.checkIn();
            }
        },
        /**
         * Tells screen reader users once per section when 5 minutes and when 1 minute are left. A warning is skipped
         * when the section is not longer than its threshold (assessment.time-scale can make sections that short).
         */
        announceTimeLeft() {
            const remaining = this.remainingMs;
            const limitMs = this.timing.limits[TIME_KEYS[this.timing.section]] * 1000;
            let threshold = null;
            if (remaining <= TIMER_URGENT_MS) {
                threshold = 'urgent';
                // Once one minute is left, the 5-minute warning is out of date.
                if (!this.timeWarnings.urgent) this.timeWarnings.warning = true;
            } else if (remaining <= TIMER_WARNING_MS) {
                threshold = 'warning';
            }
            if (!threshold || this.timeWarnings[threshold]) return;
            this.timeWarnings[threshold] = true;
            if (limitMs <= (threshold === 'urgent' ? TIMER_URGENT_MS : TIMER_WARNING_MS)) return;
            const minutes = Math.max(1, Math.ceil(remaining / 60000));
            this.liveMessage = `${minutes} ${minutes === 1 ? 'minute' : 'minutes'} left for the ${this.sectionName}.`;
        },
        timeUp() {
            const current = this.timing.section;
            this.timeUpNote = current === 'design'
                ? "Time's up: your assessment was submitted."
                : `Time's up for the ${SECTION_NAMES[current]}: your answers were saved.`;
            if (current === 'design') {
                this.submit(true);
            } else {
                this.advanceSection(true);
            }
        },
        onVisibilityChange() {
            if (document.visibilityState === 'hidden') {
                this.onFocusLost();
                return;
            }
            this.onFocusBack();
            // Background tabs run timers late; catch up as soon as the tab is visible again.
            this.tick();
        },
        /**
         * The page lost the focus during a timed section: the candidate switched tab (visibilitychange) or went to
         * another window or application (window blur). Switching tab fires both events; this counts it once.
         */
        onFocusLost() {
            if (!LEAVE_DETECTION_ENABLED) return;
            if (!this.timed || this.away || this.ownDialogOpen) return;
            this.away = true;
            this.awayStartedAt = Date.now();
            this.leftCount++;
            this.reportFocus('left');
            if (this.leftCount >= MAX_LEAVES) {
                this.endForLeaving();
            }
        },
        /** The candidate is back: warn them, unless the assessment has ended meanwhile. */
        onFocusBack() {
            if (!LEAVE_DETECTION_ENABLED) return;
            if (!this.away) return;
            this.away = false;
            this.reportFocus('back');
            if (!this.inProgress || this.endingForLeaving || this.leftCount >= MAX_LEAVES) return;
            const seconds = Math.max(1, Math.round((Date.now() - this.awayStartedAt) / 1000));
            this.awayWarning = {
                duration: seconds < 60 ? seconds + (seconds === 1 ? ' second' : ' seconds') : formatSeconds(seconds) + ' minutes'
            };
            this.$nextTick(() => this.$refs.awayOk && this.$refs.awayOk.focus());
        },
        /**
         * The candidate left for the second time: send the current section's answers and finish the assessment.
         * Runs while the page is in the background; the result is waiting when the candidate comes back.
         */
        async endForLeaving() {
            if (!LEAVE_DETECTION_ENABLED) return;
            // A submit already running finishes the assessment by itself.
            if (this.endingForLeaving || this.submitting || !this.inProgress) return;
            this.endingForLeaving = true;
            this.endError = '';
            this.awayWarning = null;
            this.confirmingSubmit = false;
            this.confirmingAdvance = false;
            this.stopTicking();
            try {
                // A section change already on its way is saved first; the leave must reach the server before this.
                while (this.advancing) {
                    await new Promise(resolve => setTimeout(resolve, 100));
                }
                await this.focusReports;
                const current = this.timing.section;
                const response = await fetch('/api/assessment/end', {
                    method: 'POST',
                    headers: { 'Content-Type': 'application/json' },
                    credentials: 'include',
                    body: JSON.stringify({
                        assessmentId: this.assessment.id,
                        section: current,
                        multipleChoiceAnswers: current === 'mc' ? this.mcAnswers : null,
                        reviewAnswer: current === 'review' ? this.reviewAnswer : null,
                        designAnswer: current === 'design' ? this.designAnswer : null
                    })
                });
                if (this.handleUnauthorized(response)) return;
                const data = await response.json();
                if (!response.ok) {
                    this.endError = data.message || 'Could not submit the assessment.';
                    return;
                }
                this.result = data;
                this.openSection('result');
                this.startPolling();
            } catch (e) {
                console.error('End error:', e);
                this.endError = 'Could not reach the server to submit the assessment. Please try again.';
            } finally {
                this.endingForLeaving = false;
            }
        },
        /**
         * Tells the server the candidate left the page or came back; the server counts and times it. Errors are
         * only logged: reporting must never interrupt the assessment.
         */
        reportFocus(state) {
            if (!LEAVE_DETECTION_ENABLED) return;
            const assessmentId = this.assessment.id;
            this.focusReports = this.focusReports
                .then(() => fetch('/api/assessment/focus', {
                    method: 'POST',
                    headers: { 'Content-Type': 'application/json' },
                    credentials: 'include',
                    // The tab may be in the background or closing.
                    keepalive: true,
                    body: JSON.stringify({ assessmentId, state })
                }))
                .catch(e => console.error('Focus report error:', e));
        },
        timeUsedText(key) {
            if (!this.result || !this.result.timeUsed) return '';
            const used = this.result.timeUsed[TIME_KEYS[key]];
            if (used == null) return '';
            // An assessment without time limits has no limits to compare with.
            const limit = this.result.limits ? this.result.limits[TIME_KEYS[key]] : null;
            return limit == null ? formatSeconds(used) : `${formatSeconds(used)} of ${formatSeconds(limit)}`;
        },
        startPolling() {
            this.stopPolling();
            this.evaluation = null;
            this.resetResultPanel();
            this.pollTimedOut = false;
            this.pollEvaluation(this.pollId, Date.now());
        },
        stopPolling() {
            // A new id makes any request still in flight drop its result and stop.
            this.pollId++;
            clearTimeout(this.pollTimer);
            this.pollTimer = null;
        },
        async pollEvaluation(id, startedAt) {
            try {
                const response = await fetch(`/api/assessment/results/${this.result.resultId}/evaluation`, {
                    credentials: 'include'
                });
                if (id !== this.pollId) return;
                if (this.handleUnauthorized(response)) return;
                if (response.ok) {
                    const data = await response.json();
                    if (id !== this.pollId) return;
                    this.evaluation = data;
                }
            } catch (e) {
                // A network hiccup: keep polling.
                console.error('Evaluation error:', e);
                if (id !== this.pollId) return;
            }
            if (this.gradingFinished) return;
            if (Date.now() - startedAt >= GRADING_POLL_TIMEOUT_MS) {
                this.pollTimedOut = true;
                return;
            }
            this.pollTimer = setTimeout(() => this.pollEvaluation(id, startedAt), GRADING_POLL_INTERVAL_MS);
        },
        gradeMeta(part) {
            if (part.state === 'done') return `${part.data.points}/${part.data.maxPoints} points`;
            if (part.state === 'failed') return 'Not graded';
            return 'Grading…';
        },
        partPointsText(part) {
            if (part.state === 'done') return `${part.data.points} / ${part.data.maxPoints}`;
            if (part.state === 'failed') return 'not graded';
            return 'grading…';
        },
        /** Whether the code review ({@code key} "review") or the design answer ("design") has any text. */
        answered(key) {
            return (key === 'review' ? this.reviewAnswer : this.designAnswer).trim().length > 0;
        },
        /** A warning for the confirmation when the answer is empty or very short; '' when it is not. */
        shortAnswerWarning(answer, key) {
            const length = answer.trim().length;
            const what = key === 'review' ? 'review' : 'design';
            if (length === 0) return `You haven't written a ${what} yet.`;
            if (length < SHORT_ANSWER_CHARS) return `Your ${what} is very short (${length} characters).`;
            return '';
        },
        /** The graded items of an answer; empty until it is graded. */
        partItems(key) {
            const part = this.evaluationParts.find(p => p.key === key);
            return part && part.data && part.data.items ? part.data.items : [];
        },
        hiddenUntilGraded(key) {
            const part = this.evaluationParts.find(p => p.key === key);
            const what = key === 'review' ? 'The planted issues' : 'What a strong answer covers';
            if (part && part.state === 'failed') return 'This answer could not be graded.';
            return what + ' will be shown here once your answer is graded.';
        },
        /** "3 of 5 issues found, 1 partly" or the same for rubric points. */
        coverageText(part) {
            const items = part.data.items;
            const found = items.filter(i => i.verdict === 'COVERED').length;
            const partly = items.filter(i => i.verdict === 'PARTIAL').length;
            const noun = part.key === 'review' ? 'issues found' : 'points covered';
            return `${found} of ${items.length} ${noun}` + (partly ? `, ${partly} partly` : '');
        },
        resetResultPanel() {
            this.resultPanelKey = null;
            this.panelParts = {};
            this.resultPanelOpener = null;
        },
        openResultPanel(key, event) {
            this.resultPanelOpener = event ? event.currentTarget : null;
            this.resultPanelKey = key;
        },
        onPanelLoaded({ key, data }) {
            this.panelParts = { ...this.panelParts, [key]: data };
        },
        closeResultPanel() {
            this.resultPanelKey = null;
            const opener = this.resultPanelOpener;
            this.resultPanelOpener = null;
            this.$nextTick(() => {
                if (opener && document.body.contains(opener)) opener.focus();
            });
        },
        handleUnauthorized(response) {
            if (response.status !== 401) return false;
            localStorage.removeItem('authenticated');
            localStorage.removeItem('username');
            this.$router.push('/login');
            return true;
        },
        openSection(key) {
            this.section = key;
            this.confirmingSubmit = false;
            this.confirmingAdvance = false;
            this.advanceError = '';
            window.scrollTo({ top: 0 });
        },
        openQuestion(index) {
            this.mcIndex = index;
            this.openSection('mc');
        },
        nextFromQuestion() {
            if (this.mcIndex < this.questions.length - 1) {
                this.openQuestion(this.mcIndex + 1);
            } else if (this.result) {
                this.openSection('review');
            } else {
                this.confirmingAdvance = true;
            }
        },
        isAnswered(index) {
            return this.mcAnswers[index] !== null;
        },
        canOpenQuestion(index) {
            return !!this.result || index <= this.firstUnanswered;
        },
        dotClass(index) {
            if (!this.result) {
                return { current: index === this.mcIndex, answered: this.isAnswered(index) };
            }
            const correct = this.result.multipleChoiceResults[index].correct;
            return { current: index === this.mcIndex, 'dot-correct': correct, 'dot-wrong': !correct };
        },
        optionClass(oi) {
            if (!this.result) return { selected: this.mcAnswers[this.mcIndex] === oi };
            return {
                'option-correct': oi === this.currentResult.correctOptionIndex,
                'option-wrong': oi === this.currentResult.yourAnswer && !this.currentResult.correct
            };
        },
        /** What a screen reader says for question dot {@code index}. */
        dotLabel(index) {
            let state;
            if (this.result) {
                state = this.result.multipleChoiceResults[index].correct ? 'correct' : 'incorrect';
            } else if (index === this.mcIndex) {
                state = 'current';
            } else if (!this.canOpenQuestion(index)) {
                state = 'locked';
            } else {
                state = this.isAnswered(index) ? 'answered' : 'not answered';
            }
            return `Question ${index + 1}, ${state}`;
        },
        /**
         * Multiple-choice shortcuts: A-D or 1-4 choose an option, Enter goes to the next question. Off while typing,
         * while a dialog or confirmation is open, and with Ctrl, Alt or Meta.
         */
        onShortcut(event) {
            if (!this.assessment || this.section !== 'mc') return;
            if (this.resultPanelKey || this.awayWarning || this.confirmingAdvance || this.advancing || this.endingForLeaving) return;
            if (!event.key || event.ctrlKey || event.altKey || event.metaKey || event.defaultPrevented) return;
            const target = event.target;
            if (isTextTarget(target)) return;
            if (event.key === 'Enter') {
                // A focused button or link handles Enter itself.
                if (event.repeat || (target.closest && target.closest('button, a, summary'))) return;
                if (this.result || this.isAnswered(this.mcIndex)) {
                    event.preventDefault();
                    this.nextFromQuestion();
                }
                return;
            }
            if (this.result || event.key.length !== 1) return;
            const key = event.key.toLowerCase();
            const index = OPTION_KEYS.map(keys => keys.indexOf(key)).find(i => i !== -1);
            if (index === undefined || index >= this.currentQuestion.options.length) return;
            event.preventDefault();
            this.mcAnswers[this.mcIndex] = index;
        },
        warnBeforeUnload(event) {
            if (this.inProgress) {
                event.preventDefault();
                event.returnValue = '';
            }
        }
    },
    beforeRouteLeave(to) {
        // Logout and expired sessions go to /login; the answers are lost either way, so don't ask.
        if (!this.inProgress || to.path === '/login') return true;
        this.ownDialogOpen = true;
        try {
            return window.confirm('Leave the assessment? Your answers will be lost.');
        } finally {
            this.ownDialogOpen = false;
        }
    },
    created() {
        if (!this.level) {
            this.$router.replace('/interview/seniority');
            return;
        }
        this.loadAssessment();
        loadTimeLimits().then(limits => { this.timeLimits = limits; });
        loadUserSettings().then(settings => { this.untimed = !!settings && settings.timedAssessments === false; });
    },
    mounted() {
        window.addEventListener('beforeunload', this.warnBeforeUnload);
        if (LEAVE_DETECTION_ENABLED) {
            window.addEventListener('blur', this.onFocusLost);
            window.addEventListener('focus', this.onFocusBack);
        }
        document.addEventListener('visibilitychange', this.onVisibilityChange);
        document.addEventListener('keydown', this.onShortcut);
    },
    unmounted() {
        this.destroyed = true;
        window.removeEventListener('beforeunload', this.warnBeforeUnload);
        if (LEAVE_DETECTION_ENABLED) {
            window.removeEventListener('blur', this.onFocusLost);
            window.removeEventListener('focus', this.onFocusBack);
        }
        document.removeEventListener('visibilitychange', this.onVisibilityChange);
        document.removeEventListener('keydown', this.onShortcut);
        this.stopPolling();
        this.stopGeneration();
        this.stopTicking();
    }
};
