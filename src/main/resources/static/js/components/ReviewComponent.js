/**
 * Review mistakes (spaced repetition): questions you got wrong or skipped come back on a schedule until they stick.
 * The server owns the schedule; this page only shows it and runs the session with QuizRunner.
 *
 * Endpoints: GET /api/review/summary { dueCount, totalCount, nextDueAt, boxes[5] }, POST /api/review/start { count }
 * and POST /api/review/answer (called by QuizRunner). All text is shown with {{ }}, never v-html.
 */
const REVIEW_COUNT = 10;

const ReviewComponent = {
    components: { AppNavbar, QuizRunner },
    template: `
        <div class="main-app">
            <app-navbar></app-navbar>

            <main class="content">
                <div class="container learning">
                    <div class="dashboard-header">
                        <h2 ref="heading" tabindex="-1">Review mistakes</h2>
                        <p class="subtitle-text">Questions you got wrong or skipped come back on a schedule until you know them.</p>
                    </div>

                    <div v-if="loading" class="info-section loading-box" role="status">
                        <div class="spinner"></div>
                        <p>Loading your review…</p>
                    </div>

                    <div v-else-if="loadError" class="info-section">
                        <div class="alert alert-error" role="alert"><span class="alert-icon">⚠️</span>{{ loadError }}</div>
                        <div class="page-actions">
                            <button type="button" class="btn btn-secondary" @click="$router.push('/dashboard')">Back</button>
                            <button type="button" class="btn btn-primary btn-inline" @click="loadSummary">Try Again</button>
                        </div>
                    </div>

                    <div v-else-if="starting" class="info-section loading-box" role="status">
                        <div class="spinner"></div>
                        <p>Picking your questions…</p>
                    </div>

                    <template v-else-if="session">
                        <div v-if="session.message && !summaryShown" class="alert alert-warning" role="status">
                            <span class="alert-icon" aria-hidden="true">ℹ️</span>{{ session.message }}
                        </div>
                        <quiz-runner :key="session.sessionId" :session="session" answer-url="/api/review/answer"
                                     again-label="Review more" back-label="Back to review"
                                     @done="onSessionDone"
                                     @again="endSession" @back="endSession"></quiz-runner>
                    </template>

                    <section v-else-if="summary" class="info-section review-summary" aria-label="Review summary">
                        <p class="review-due" role="status">
                            <strong>{{ summary.dueCount }}</strong>
                            {{ summary.dueCount === 1 ? 'question is' : 'questions are' }} due
                        </p>
                        <p class="results-sub">{{ totalText }}</p>
                        <p v-if="summary.dueCount === 0" class="review-note">{{ nothingDueText }}</p>
                        <p v-else-if="nextDueText" class="results-sub">Next review after these: {{ nextDueText }}</p>

                        <ul class="review-boxes" aria-label="Questions in each box">
                            <li v-for="(n, i) in boxes" :key="i">Box {{ i + 1 }}: {{ n }}</li>
                        </ul>

                        <p class="footer-hint">
                            Only answers from assessments you finish from now on are collected here. Older results are not included.
                        </p>

                        <div v-if="error" class="alert alert-error" role="alert"><span class="alert-icon">⚠️</span>{{ error }}</div>

                        <div class="page-actions">
                            <button type="button" class="btn btn-secondary" @click="$router.push('/dashboard')">Back</button>
                            <button v-if="summary.dueCount === 0" type="button" class="btn btn-secondary"
                                    @click="$router.push('/practice')">Practise a topic</button>
                            <button type="button" class="btn btn-primary btn-inline" :disabled="!canStart" @click="start">Start review</button>
                        </div>
                    </section>
                </div>
            </main>
        </div>
    `,
    data() {
        return {
            summary: null,
            loading: false,
            loadError: '',
            starting: false,
            error: '',
            session: null,
            summaryShown: false,
            destroyed: false
        };
    },
    computed: {
        boxes() {
            const boxes = (this.summary && this.summary.boxes) || [];
            return [0, 1, 2, 3, 4].map(i => boxes[i] || 0);
        },
        canStart() {
            return !this.starting && !!this.summary && this.summary.dueCount > 0;
        },
        nextDueText() {
            return this.summary && this.summary.nextDueAt ? formatResultDate(this.summary.nextDueAt) : '';
        },
        totalText() {
            const total = this.summary.totalCount;
            const later = Math.max(0, total - this.summary.dueCount);
            if (total === 0) return 'No questions are scheduled yet.';
            return `${total} ${total === 1 ? 'question' : 'questions'} in total, ${later} scheduled for later.`;
        },
        nothingDueText() {
            if (this.summary.totalCount === 0) {
                return 'Nothing to review yet. Complete an assessment first. Mistakes are collected from assessments you finish from now on.';
            }
            return this.nextDueText
                ? `Nothing is due. Next review: ${this.nextDueText}. Come back then, or practise a topic.`
                : 'Nothing is due. Come back tomorrow, or practise a topic.';
        }
    },
    methods: {
        handleUnauthorized() {
            localStorage.removeItem('authenticated');
            localStorage.removeItem('username');
            this.$router.push('/login');
        },
        focusHeading() {
            this.$nextTick(() => {
                if (this.$refs.heading) this.$refs.heading.focus();
            });
        },
        async readMessage(response, fallback) {
            try {
                return (await response.json()).message || fallback;
            } catch (e) {
                return fallback;
            }
        },
        async loadSummary() {
            this.loading = true;
            this.loadError = '';
            try {
                const response = await fetch('/api/review/summary', { credentials: 'include' });
                if (this.destroyed) return;
                if (response.status === 401) {
                    this.handleUnauthorized();
                    return;
                }
                if (!response.ok) {
                    this.loadError = await this.readMessage(response, 'Could not load your review.');
                    return;
                }
                this.summary = await response.json();
            } catch (e) {
                console.error('Review summary error:', e);
                if (!this.destroyed) this.loadError = 'Could not reach the server. Please try again.';
            } finally {
                if (!this.destroyed) {
                    this.loading = false;
                    this.focusHeading();
                }
            }
        },
        async start() {
            if (!this.canStart) return;
            this.starting = true;
            this.error = '';
            try {
                const response = await fetch('/api/review/start', {
                    method: 'POST',
                    credentials: 'include',
                    headers: { 'Content-Type': 'application/json' },
                    body: JSON.stringify({ count: REVIEW_COUNT })
                });
                if (this.destroyed) return;
                if (response.status === 401) {
                    this.handleUnauthorized();
                    return;
                }
                if (!response.ok) {
                    // 409 (nothing due, or an assessment is running) and 429 carry a message to show as it is.
                    this.error = await this.readMessage(response, 'Could not start the review.');
                    return;
                }
                const body = await response.json();
                if (this.destroyed) return;
                if (!body || !Array.isArray(body.questions) || !body.questions.length) {
                    this.error = 'Nothing is due for review right now.';
                    return;
                }
                this.summaryShown = false;
                this.session = body;
            } catch (e) {
                console.error('Review start error:', e);
                if (!this.destroyed) this.error = 'Could not reach the server. Please try again.';
            } finally {
                if (!this.destroyed) {
                    this.starting = false;
                    this.focusHeading();
                }
            }
        },
        /** Leave the finished (or replaced) session and show the summary again, with fresh numbers. */
        onSessionDone() {
            this.summaryShown = true;
            window.dispatchEvent(new CustomEvent('review-updated'));
        },
        async endSession() {
            this.session = null;
            this.summaryShown = false;
            await this.loadSummary();
            window.dispatchEvent(new CustomEvent('review-updated'));
        }
    },
    created() {
        this.loadSummary();
    },
    unmounted() {
        this.destroyed = true;
    }
};
