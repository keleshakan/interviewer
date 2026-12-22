/**
 * Result detail: one past assessment. Points per part, the graded code review and design (opened in the result
 * panel) and every multiple-choice question with its options, the user's answer, the correct answer and the explanation.
 *
 * Data comes from GET /api/learning/results/{id}. While a part is still PENDING the page polls
 * GET /api/assessment/results/{id}/evaluation, the same way the result page of an assessment does.
 * Old results have no saved options (options is null); they show only your answer and the correct answer.
 * All text is shown with {{ }} only, never v-html.
 */
const RESULT_DETAIL_PANEL_KEYS = ['review', 'design'];
const RESULT_DETAIL_PART_STATE = { PENDING: 'pending', DONE: 'done', FAILED: 'failed' };

const ResultDetailComponent = {
    components: { AppNavbar, ResultPanel },
    template: `
        <div class="main-app">
            <app-navbar></app-navbar>

            <main class="content">
                <div class="container learning">
                    <div class="dashboard-header">
                        <h2 ref="heading" tabindex="-1">{{ detail ? 'Assessment result' : 'Result' }}</h2>
                        <p v-if="detail" class="subtitle-text">{{ detail.levelLabel || detail.level }} · {{ dateText }}</p>
                    </div>

                    <div v-if="loading" class="info-section loading-box" role="status">
                        <div class="spinner"></div>
                        <p>Loading the result…</p>
                    </div>

                    <div v-else-if="notFound" class="info-section empty-state">
                        <h3>Result not found</h3>
                        <p>This result does not exist or is not yours.</p>
                        <router-link to="/results" class="btn btn-primary btn-inline results-open">Back to Results History</router-link>
                    </div>

                    <div v-else-if="error" class="info-section">
                        <div class="alert alert-error" role="alert"><span class="alert-icon">⚠️</span>{{ error }}</div>
                        <div class="page-actions">
                            <router-link to="/results" class="btn btn-secondary btn-inline results-open">Back</router-link>
                            <button type="button" class="btn btn-primary btn-inline" @click="load">Try Again</button>
                        </div>
                    </div>

                    <template v-else-if="detail">
                        <section class="info-section" aria-labelledby="result-detail-summary">
                            <h3 id="result-detail-summary">Points</h3>
                            <p class="score">{{ totalText }}</p>
                            <p class="points-breakdown">
                                Multiple choice: <strong>{{ detail.multipleChoicePoints }} / {{ detail.multipleChoiceMaxPoints }}</strong>
                                ({{ detail.correctCount }} of {{ detail.totalCount }} correct)
                            </p>
                            <p v-if="timeText" class="time-used">Time used: {{ timeText }}</p>
                            <p v-if="gradingSlow" class="evaluation-note" role="status">
                                Grading is taking longer than usual. Reload this page later to see the grades.
                            </p>

                            <div class="evaluation-grid">
                                <div v-for="part in parts" :key="part.key" class="evaluation-card">
                                    <div class="evaluation-head">
                                        <h4>{{ part.label }}</h4>
                                        <span v-if="part.state === 'done'" class="evaluation-score">
                                            {{ part.points }}<span class="evaluation-max"> / {{ part.maxPoints }}</span>
                                        </span>
                                    </div>
                                    <div v-if="part.state === 'pending'" class="evaluation-pending">
                                        <span class="spinner spinner-sm"></span>
                                        <p>Pending: grading… this can take a moment.</p>
                                    </div>
                                    <p v-else-if="part.state === 'slow'" class="evaluation-note">
                                        Pending: grading is taking longer than usual.
                                    </p>
                                    <p v-else-if="part.state === 'failed'" class="evaluation-note">
                                        This part could not be graded automatically.
                                    </p>
                                    <p v-else class="evaluation-meta">Graded, worth up to {{ part.maxPoints }} points.</p>
                                    <button v-if="part.canOpen && (part.state === 'done' || part.state === 'failed')" type="button"
                                            class="btn btn-secondary btn-sm evaluation-solution-btn"
                                            @click="openPanel(part.key, $event)">Open details</button>
                                </div>
                            </div>
                        </section>

                        <section class="info-section" aria-labelledby="result-detail-mc">
                            <h3 id="result-detail-mc">Multiple-choice questions</h3>
                            <p v-if="hasOldQuestions" class="evaluation-note">
                                This result was saved before all answer options were kept, so some questions show only your answer and the correct answer.
                            </p>
                            <p v-if="!detail.questions || !detail.questions.length" class="evaluation-note">
                                No questions were saved for this result.
                            </p>
                            <ol v-else class="detail-questions">
                                <li v-for="q in detail.questions" :key="q.number" class="detail-question">
                                    <div class="detail-question-head">
                                        <h4>Question {{ q.number }}<span v-if="q.topic" class="detail-topic"> · {{ q.topic }}</span></h4>
                                        <span class="verdict-chip" :class="q.correct ? 'verdict-covered' : 'verdict-missed'">
                                            {{ q.correct ? 'Correct' : 'Incorrect' }}
                                        </span>
                                    </div>
                                    <p v-if="q.scenario">{{ q.scenario }}</p>
                                    <pre v-if="q.code" class="code-snippet" tabindex="0"
                                         :aria-label="'Code for question ' + q.number"><code>{{ q.code }}</code></pre>
                                    <p class="detail-question-text"><strong>{{ q.question }}</strong></p>

                                    <ul v-if="q.options && q.options.length" class="detail-options">
                                        <li v-for="(opt, oi) in q.options" :key="oi" class="detail-option"
                                            :class="{ 'detail-option-correct': opt === q.correctAnswer, 'detail-option-yours': opt === q.yourAnswer }">
                                            <span class="option-letter">{{ letters[oi] }}</span>
                                            <span class="option-text">{{ opt }}</span>
                                            <span v-if="opt === q.yourAnswer" class="detail-mark">Your answer</span>
                                            <span v-if="opt === q.correctAnswer" class="detail-mark">Correct answer</span>
                                        </li>
                                    </ul>
                                    <ul v-else class="detail-options">
                                        <li class="detail-option">
                                            <span class="detail-mark">Your answer</span>
                                            <span class="option-text">{{ q.yourAnswer != null ? q.yourAnswer : 'No answer given' }}</span>
                                        </li>
                                        <li class="detail-option detail-option-correct">
                                            <span class="detail-mark">Correct answer</span>
                                            <span class="option-text">{{ q.correctAnswer }}</span>
                                        </li>
                                    </ul>
                                    <p v-if="q.options && q.yourAnswer == null" class="evaluation-note">You did not answer this question.</p>

                                    <p v-if="q.explanation" class="detail-explanation"><strong>Explanation:</strong> {{ q.explanation }}</p>
                                </li>
                            </ol>
                        </section>

                        <div class="page-footer">
                            <router-link to="/results" class="btn btn-secondary btn-inline results-open">Back to Results History</router-link>
                        </div>
                    </template>

                    <result-panel v-if="panelKey && detail" :result-id="detail.id" :initial-key="panelKey"
                                  :parts-state="partsState" :cached="panelParts"
                                  @loaded="onPanelLoaded" @close="closePanel"></result-panel>
                </div>
            </main>
        </div>
    `,
    data() {
        return {
            letters: OPTION_LETTERS,
            loading: false,
            error: '',
            notFound: false,
            detail: null,
            pollTimedOut: false,
            pollId: 0,
            pollTimer: null,
            destroyed: false,
            loadId: 0,
            panelKey: null,
            panelParts: {},
            panelOpener: null
        };
    },
    computed: {
        dateText() {
            return formatResultDate(this.detail && this.detail.completedAt) || 'Unknown date';
        },
        totalText() {
            const d = this.detail;
            if (d.totalPoints != null) return `${d.totalPoints} / ${d.maxPoints}`;
            return this.parts.some(p => p.state === 'pending' || p.state === 'slow')
                ? 'Total pending until grading is finished' : 'Total not available';
        },
        /** One entry per graded part, with a state the template and the panel understand. */
        parts() {
            return (this.detail.parts || []).map(p => {
                let state = RESULT_DETAIL_PART_STATE[p.status] || 'pending';
                if (state === 'pending' && this.pollTimedOut) state = 'slow';
                return {
                    key: p.key,
                    label: RESULT_PART_LABELS[p.key] || p.key,
                    state,
                    points: p.points,
                    maxPoints: p.maxPoints,
                    canOpen: RESULT_DETAIL_PANEL_KEYS.includes(p.key)
                };
            });
        },
        partsState() {
            const state = {};
            this.parts.forEach(p => { state[p.key] = p.state; });
            return state;
        },
        gradingSlow() {
            return this.parts.some(p => p.state === 'slow');
        },
        hasOldQuestions() {
            return (this.detail.questions || []).some(q => !q.options);
        },
        timeText() {
            const used = this.detail.timeUsed;
            if (!used) return '';
            const items = [
                ['Multiple choice', used.multipleChoice],
                ['Code review', used.codeReview],
                ['Design', used.design]
            ].filter(([, seconds]) => seconds != null)
                .map(([label, seconds]) => `${label} ${formatSeconds(seconds)}`);
            return items.join(' · ');
        }
    },
    watch: {
        '$route.params.id'() {
            // The same component is reused when only the id changes.
            if (this.$route.name === 'ResultDetail') this.load();
        }
    },
    methods: {
        handleUnauthorized(response) {
            if (response.status !== 401) return false;
            localStorage.removeItem('authenticated');
            localStorage.removeItem('username');
            this.$router.push('/login');
            return true;
        },
        async load() {
            const id = ++this.loadId;
            this.stopPolling();
            this.panelKey = null;
            this.panelParts = {};
            this.loading = true;
            this.error = '';
            this.notFound = false;
            this.detail = null;
            this.pollTimedOut = false;
            try {
                const response = await fetch(`/api/learning/results/${encodeURIComponent(this.$route.params.id)}`, {
                    credentials: 'include'
                });
                if (this.destroyed || id !== this.loadId) return;
                if (this.handleUnauthorized(response)) return;
                if (response.status === 404) {
                    this.notFound = true;
                    return;
                }
                if (!response.ok) {
                    let message = '';
                    try {
                        message = (await response.json()).message || '';
                    } catch (e) {
                        // No JSON body: use the plain text below.
                    }
                    if (this.destroyed || id !== this.loadId) return;
                    this.error = message || 'Could not load this result.';
                    return;
                }
                const body = await response.json();
                if (this.destroyed || id !== this.loadId) return;
                this.detail = body;
            } catch (e) {
                console.error('Result detail error:', e);
                if (this.destroyed || id !== this.loadId) return;
                this.error = 'Could not reach the server. Please try again.';
            } finally {
                if (!this.destroyed && id === this.loadId) {
                    this.loading = false;
                    this.$nextTick(() => {
                        if (this.$refs.heading) this.$refs.heading.focus();
                    });
                    if (this.detail && this.parts.some(p => p.state === 'pending')) this.startPolling();
                }
            }
        },
        startPolling() {
            this.stopPolling();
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
                const response = await fetch(`/api/assessment/results/${encodeURIComponent(this.detail.id)}/evaluation`, {
                    credentials: 'include'
                });
                if (this.destroyed || id !== this.pollId) return;
                if (this.handleUnauthorized(response)) return;
                if (response.status === 404) return; // The result is gone: nothing left to wait for.
                if (response.ok) {
                    const data = await response.json();
                    if (this.destroyed || id !== this.pollId) return;
                    this.applyEvaluation(data);
                }
            } catch (e) {
                // A network hiccup: keep polling.
                console.error('Evaluation error:', e);
                if (this.destroyed || id !== this.pollId) return;
            }
            if (!this.parts.some(p => p.state === 'pending')) return;
            if (Date.now() - startedAt >= GRADING_POLL_TIMEOUT_MS) {
                this.pollTimedOut = true;
                return;
            }
            this.pollTimer = setTimeout(() => this.pollEvaluation(id, startedAt), GRADING_POLL_INTERVAL_MS);
        },
        /** Copies the grades of the evaluation endpoint into the parts of this page. */
        applyEvaluation(evaluation) {
            const graded = evaluation && Array.isArray(evaluation.parts) ? evaluation.parts : [];
            this.detail.parts = this.detail.parts.map(p => {
                if (p.status !== 'PENDING') return p;
                const g = graded.find(e => e.key === p.key);
                // Like the result page: a part the server no longer lists is treated as not graded.
                if (!g) return { ...p, status: 'FAILED', points: null };
                if (g.status === 'DONE') return { ...p, status: 'DONE', points: g.points, maxPoints: g.maxPoints != null ? g.maxPoints : p.maxPoints };
                if (g.status === 'FAILED') return { ...p, status: 'FAILED', points: null };
                return p;
            });
            if (evaluation && evaluation.totalPoints != null) this.detail.totalPoints = evaluation.totalPoints;
        },
        openPanel(key, event) {
            this.panelOpener = event ? event.currentTarget : null;
            this.panelKey = key;
        },
        onPanelLoaded({ key, data }) {
            this.panelParts = { ...this.panelParts, [key]: data };
        },
        closePanel() {
            this.panelKey = null;
            const opener = this.panelOpener;
            this.panelOpener = null;
            this.$nextTick(() => {
                if (opener && document.body.contains(opener)) opener.focus();
            });
        }
    },
    created() {
        this.load();
    },
    unmounted() {
        this.destroyed = true;
        this.stopPolling();
    }
};
