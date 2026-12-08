const OPTION_LETTERS = ['A', 'B', 'C', 'D'];
// The coding and classic answers are graded in the background; poll for the result.
const GRADING_POLL_INTERVAL_MS = 5000;
const GRADING_POLL_TIMEOUT_MS = 15 * 60 * 1000;

const AssessmentComponent = {
    components: { AppNavbar },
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
                        <button v-if="assessment" type="button" class="btn btn-secondary btn-sm"
                                @click="$router.push('/interview/seniority')">
                            {{ result ? 'New Assessment' : 'Exit' }}
                        </button>
                    </div>

                    <div v-if="loading" class="info-section loading-box">
                        <div class="spinner"></div>
                        <h3>Generating your assessment…</h3>
                        <p>The AI is writing 10 multiple-choice, 1 coding and 1 classic question. On a local model this can take a few minutes.</p>
                    </div>

                    <div v-else-if="error" class="info-section">
                        <div class="alert alert-error"><span class="alert-icon">⚠️</span>{{ error }}</div>
                        <div class="page-actions">
                            <button class="btn btn-secondary" @click="$router.push('/interview/seniority')">Change Level</button>
                            <button class="btn btn-primary btn-inline" @click="loadAssessment">Try Again</button>
                        </div>
                    </div>

                    <template v-else-if="assessment">
                        <nav class="stepper">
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

                        <section v-if="section === 'mc'" class="info-section">
                            <div class="question-nav">
                                <button v-for="(q, i) in questions" :key="i" type="button" class="question-dot"
                                        :class="dotClass(i)" :disabled="!canOpenQuestion(i)" @click="openQuestion(i)">
                                    {{ i + 1 }}
                                </button>
                            </div>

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

                            <div class="page-footer">
                                <button type="button" class="btn btn-secondary" :disabled="mcIndex === 0"
                                        @click="openQuestion(mcIndex - 1)">← Back</button>
                                <span v-if="!result && !isAnswered(mcIndex)" class="footer-hint">Select an answer to continue</span>
                                <button type="button" class="btn btn-primary btn-inline"
                                        :disabled="!result && !isAnswered(mcIndex)" @click="nextFromQuestion">
                                    {{ mcIndex < questions.length - 1 ? 'Next →' : 'Continue to Coding →' }}
                                </button>
                            </div>
                        </section>

                        <section v-if="section === 'coding'" class="info-section">
                            <div class="coding-layout">
                                <div class="problem-panel">
                                    <h3>{{ assessment.codingQuestion.title }}</h3>
                                    <p v-if="assessment.codingQuestion.scenario" class="scenario">{{ assessment.codingQuestion.scenario }}</p>
                                    <p class="label">Your task</p>
                                    <p class="prewrap">{{ assessment.codingQuestion.description }}</p>
                                    <p class="label">Example input</p>
                                    <pre>{{ assessment.codingQuestion.exampleInput }}</pre>
                                    <p class="label">Example output</p>
                                    <pre>{{ assessment.codingQuestion.exampleOutput }}</pre>
                                    <p class="label">Constraints</p>
                                    <p class="prewrap">{{ assessment.codingQuestion.constraints }}</p>
                                </div>
                                <div class="editor-panel">
                                    <p class="label">Your solution (Java)</p>
                                    <p v-if="assessment.codingQuestion.hasTests && !result" class="editor-hint">
                                        Your program is compiled and run against hidden test inputs.
                                        Keep the way it reads the input and prints the result.
                                    </p>
                                    <textarea class="code-editor" v-model="codingAnswer" spellcheck="false"
                                              @keydown.tab="insertTab" :readonly="!!result"></textarea>
                                </div>
                            </div>

                            <div class="page-footer">
                                <button type="button" class="btn btn-secondary"
                                        @click="openQuestion(questions.length - 1)">← Back to Questions</button>
                                <button type="button" class="btn btn-primary btn-inline"
                                        @click="openSection('classic')">Continue to Classic Question →</button>
                            </div>
                        </section>

                        <section v-if="section === 'classic'" class="info-section">
                            <p v-if="assessment.classicQuestion.scenario" class="scenario">{{ assessment.classicQuestion.scenario }}</p>
                            <p class="question-text">{{ assessment.classicQuestion.question }}</p>
                            <textarea class="text-answer" v-model="classicAnswer"
                                      placeholder="Write your answer here…" :readonly="!!result"></textarea>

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
                                <button type="button" class="btn btn-secondary" @click="openSection('coding')">← Back to Coding</button>
                                <button v-if="result" type="button" class="btn btn-primary btn-inline"
                                        @click="openSection('result')">View Result →</button>
                                <button v-else type="button" class="btn btn-primary btn-inline"
                                        @click="confirmingSubmit = true">Submit Assessment</button>
                            </div>
                        </section>

                        <section v-if="section === 'result'" class="info-section result-section">
                            <p class="score">{{ result.correctCount }} / {{ result.totalCount }}</p>
                            <p>{{ scorePercent }}% of the multiple-choice questions answered correctly</p>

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
                                            {{ part.data.score }}<span class="evaluation-max">/100</span>
                                        </span>
                                    </div>
                                    <div v-if="part.state === 'pending'" class="evaluation-pending">
                                        <span class="spinner spinner-sm"></span>
                                        <p>Grading… this can take a few minutes.</p>
                                    </div>
                                    <p v-else-if="part.state === 'slow'" class="evaluation-note">
                                        Grading is taking longer than usual. Your grade will be saved when it finishes.
                                    </p>
                                    <p v-else-if="part.state === 'failed'" class="evaluation-note">
                                        This part could not be graded automatically.
                                    </p>
                                    <template v-else>
                                        <p v-if="part.data.testsTotal" class="evaluation-meta">
                                            Tests passed: {{ part.data.testsPassed }} / {{ part.data.testsTotal }}
                                        </p>
                                        <p v-if="part.data.qualityScore != null" class="evaluation-meta">
                                            Code quality: {{ part.data.qualityScore }} / 10
                                        </p>
                                        <p v-if="part.data.feedback" class="evaluation-feedback">{{ part.data.feedback }}</p>
                                    </template>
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
            codingAnswer: '',
            classicAnswer: '',
            confirmingSubmit: false,
            submitting: false,
            submitError: '',
            result: null,
            evaluation: null,
            pollTimer: null,
            pollId: 0,
            pollTimedOut: false
        };
    },
    computed: {
        level() {
            return SENIORITY_LEVELS.find(l => l.value === this.$route.query.level) || null;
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
        codingEdited() {
            return this.codingAnswer.trim() !== (this.assessment.codingQuestion.starterCode || '').trim();
        },
        classicAnswered() {
            return this.classicAnswer.trim() !== '';
        },
        scorePercent() {
            return Math.round(this.result.correctCount / this.result.totalCount * 100);
        },
        inProgress() {
            return !!this.assessment && !this.result;
        },
        evaluationParts() {
            return [
                { key: 'coding', label: 'Coding' },
                { key: 'classic', label: 'Classic Question' }
            ].map(part => {
                // undefined: not loaded yet; null: the server has no grading for this part.
                const data = this.evaluation ? this.evaluation[part.key] : undefined;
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
            const steps = [
                {
                    key: 'mc', label: 'Multiple Choice', enabled: true, done: this.allAnswered,
                    meta: review ? `${this.result.correctCount}/${this.result.totalCount} correct`
                        : `${this.answeredCount}/${this.questions.length} answered`
                },
                {
                    key: 'coding', label: 'Coding', enabled: review || this.allAnswered, done: this.codingEdited,
                    meta: review ? this.gradeMeta('coding') : (this.codingEdited ? 'Answered' : 'Not answered')
                },
                {
                    key: 'classic', label: 'Classic Question', enabled: review || this.allAnswered, done: this.classicAnswered,
                    meta: review ? this.gradeMeta('classic') : (this.classicAnswered ? 'Answered' : 'Not answered')
                }
            ];
            if (review) {
                steps.push({ key: 'result', label: 'Result', enabled: true, done: false, meta: `${this.scorePercent}%` });
            }
            return steps;
        },
        submitWarnings() {
            const warnings = [];
            if (!this.codingEdited) warnings.push("You haven't changed the coding starter code.");
            if (!this.classicAnswered) warnings.push('Your classic answer is empty.');
            return warnings;
        }
    },
    methods: {
        async loadAssessment() {
            this.loading = true;
            this.error = '';
            this.assessment = null;
            this.result = null;
            this.stopPolling();
            this.evaluation = null;
            this.section = 'mc';
            this.mcIndex = 0;
            this.confirmingSubmit = false;
            this.submitError = '';
            try {
                const response = await fetch('/api/assessment?level=' + encodeURIComponent(this.level.value), {
                    method: 'POST',
                    credentials: 'include'
                });
                if (this.handleUnauthorized(response)) return;
                const data = await response.json();
                if (!response.ok) {
                    this.error = data.message || 'Could not generate the assessment.';
                    return;
                }
                this.assessment = data;
                this.mcAnswers = data.multipleChoiceQuestions.map(() => null);
                this.codingAnswer = data.codingQuestion.starterCode || '';
                this.classicAnswer = '';
            } catch (e) {
                console.error('Assessment error:', e);
                this.error = 'Could not reach the server. Please try again.';
            } finally {
                this.loading = false;
            }
        },
        async submit() {
            this.submitting = true;
            this.submitError = '';
            try {
                const response = await fetch('/api/assessment/submit', {
                    method: 'POST',
                    headers: { 'Content-Type': 'application/json' },
                    credentials: 'include',
                    body: JSON.stringify({
                        assessmentId: this.assessment.id,
                        multipleChoiceAnswers: this.mcAnswers,
                        codingAnswer: this.codingAnswer,
                        classicAnswer: this.classicAnswer
                    })
                });
                if (this.handleUnauthorized(response)) return;
                const data = await response.json();
                if (!response.ok) {
                    this.submitError = data.message || 'Could not submit the assessment.';
                    return;
                }
                this.result = data;
                this.openSection('result');
                this.startPolling();
            } catch (e) {
                console.error('Submit error:', e);
                this.submitError = 'Could not reach the server. Please try again.';
            } finally {
                this.submitting = false;
            }
        },
        startPolling() {
            this.stopPolling();
            this.evaluation = null;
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
        gradeMeta(key) {
            const part = this.evaluationParts.find(p => p.key === key);
            if (part.state === 'done') return `${part.data.score}/100`;
            if (part.state === 'failed') return 'Not graded';
            return 'Grading…';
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
            window.scrollTo({ top: 0 });
        },
        openQuestion(index) {
            this.mcIndex = index;
            this.openSection('mc');
        },
        nextFromQuestion() {
            if (this.mcIndex < this.questions.length - 1) {
                this.openQuestion(this.mcIndex + 1);
            } else {
                this.openSection('coding');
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
        insertTab(event) {
            // After submitting, the editor is read-only: let Tab move focus as usual.
            if (this.result) return;
            event.preventDefault();
            const el = event.target;
            const start = el.selectionStart;
            this.codingAnswer = this.codingAnswer.slice(0, start) + '    ' + this.codingAnswer.slice(el.selectionEnd);
            this.$nextTick(() => { el.selectionStart = el.selectionEnd = start + 4; });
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
        return window.confirm('Leave the assessment? Your answers will be lost.');
    },
    created() {
        if (!this.level) {
            this.$router.replace('/interview/seniority');
            return;
        }
        this.loadAssessment();
    },
    mounted() {
        window.addEventListener('beforeunload', this.warnBeforeUnload);
    },
    unmounted() {
        window.removeEventListener('beforeunload', this.warnBeforeUnload);
        this.stopPolling();
    }
};
