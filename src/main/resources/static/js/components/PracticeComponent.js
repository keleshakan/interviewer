/**
 * Practice mode: pick a level, topics and a number of questions, then answer them one by one with the explanation
 * right after each answer. No timer, no score kept. Questions come from the question bank only (no live generation).
 *
 * Endpoints: GET /api/bank/stats (how many questions each topic has), POST /api/practice/start, and
 * POST /api/practice/answer (called by QuizRunner). All text is shown with {{ }}, never v-html.
 */
// The topics of an assessment, as the server knows them (AssessmentSchema.TOPICS), in the same order.
const PRACTICE_TOPICS = [
    'Java Language', 'Collections', 'Data Structures & Algorithms', 'Web & REST APIs', 'Exceptions',
    'Concurrency', 'JVM & Performance', 'Testing', 'Databases & SQL', 'Spring & Hibernate', 'System Design',
    'Security', 'Messaging & Distributed Systems', 'Build & DevOps',
    'AI-Assisted Development'
];
const PRACTICE_COUNTS = [5, 10, 15, 20];
const PRACTICE_DEFAULT_COUNT = 10;

const PracticeComponent = {
    components: { AppNavbar, QuizRunner },
    template: `
        <div class="main-app">
            <app-navbar></app-navbar>

            <main class="content">
                <div class="container learning">
                    <div class="dashboard-header">
                        <h2 ref="heading" tabindex="-1">Practice</h2>
                        <p class="subtitle-text">Answer questions from the bank at your own pace. You see the explanation after every answer.</p>
                    </div>

                    <!-- One persistent live region: text added later is announced reliably. The visible warning stays as is. -->
                    <div class="sr-only" role="status" aria-live="polite" aria-atomic="true">{{ announcement }}</div>

                    <div v-if="loadingStats" class="info-section loading-box" role="status">
                        <div class="spinner"></div>
                        <p>Loading the question bank…</p>
                    </div>

                    <div v-else-if="statsError" class="info-section">
                        <div class="alert alert-error" role="alert"><span class="alert-icon">⚠️</span>{{ statsError }}</div>
                        <div class="page-actions">
                            <button type="button" class="btn btn-secondary" @click="$router.push('/dashboard')">Back</button>
                            <button type="button" class="btn btn-primary btn-inline" @click="loadStats">Try Again</button>
                        </div>
                    </div>

                    <div v-else-if="starting" class="info-section loading-box" role="status">
                        <div class="spinner"></div>
                        <p>Picking your questions…</p>
                    </div>

                    <template v-else-if="session">
                        <div v-if="session.message && !summaryShown" class="alert alert-warning">
                            <span class="alert-icon" aria-hidden="true">ℹ️</span>{{ session.message }}
                        </div>
                        <quiz-runner :key="session.sessionId" :session="session" answer-url="/api/practice/answer"
                                     again-label="Practise again" back-label="Back to dashboard"
                                     @done="summaryShown = true"
                                     @again="endSession" @back="$router.push('/dashboard')"></quiz-runner>
                    </template>

                    <div v-else-if="empty" class="info-section empty-state">
                        <div class="card-icon">📭</div>
                        <h3>No questions yet for this selection</h3>
                        <p>{{ emptyMessage }}</p>
                        <p>Fill the bank first: open Settings, then Generation.</p>
                        <div class="page-actions practice-empty-actions">
                            <button type="button" class="btn btn-secondary" @click="empty = false">Change selection</button>
                            <button type="button" class="btn btn-primary btn-inline" @click="$router.push('/settings')">Fill the bank first</button>
                        </div>
                    </div>

                    <form v-else class="info-section practice-form" @submit.prevent="start" novalidate>
                        <fieldset class="practice-fieldset">
                            <legend>Level</legend>
                            <div class="practice-levels">
                                <label v-for="l in levels" :key="l.value" class="option" :class="{ selected: level === l.value }">
                                    <input type="radio" name="practice-level" :value="l.value" v-model="level">
                                    <span class="option-text"><span aria-hidden="true">{{ l.icon }}</span> {{ l.label }}</span>
                                </label>
                            </div>
                        </fieldset>

                        <fieldset class="practice-fieldset">
                            <legend>Topics</legend>
                            <label class="option practice-all" :class="{ selected: allSelected }">
                                <input type="checkbox" :checked="allSelected" :disabled="!availableTopics.length"
                                       @change="toggleAll($event.target.checked)">
                                <span class="option-text">All topics</span>
                            </label>
                            <div class="practice-topics">
                                <label v-for="t in topics" :key="t.name" class="option"
                                       :class="{ selected: isSelected(t.name), 'practice-disabled': t.count === 0 }">
                                    <input type="checkbox" :value="t.name" v-model="selectedTopics" :disabled="t.count === 0">
                                    <span class="option-text">{{ t.name }}
                                        <span class="results-sub">{{ countText(t.count) }}</span>
                                    </span>
                                </label>
                            </div>
                        </fieldset>

                        <div class="form-group practice-count">
                            <label for="practice-count">Number of questions</label>
                            <select id="practice-count" v-model.number="count">
                                <option v-for="n in counts" :key="n" :value="n">{{ n }}</option>
                            </select>
                        </div>

                        <div v-if="error" class="alert alert-error" role="alert"><span class="alert-icon">⚠️</span>{{ error }}</div>

                        <div class="page-actions">
                            <button type="button" class="btn btn-secondary" @click="$router.push('/dashboard')">Back</button>
                            <button type="submit" class="btn btn-primary btn-inline" :disabled="!canStart">Start practice</button>
                        </div>
                        <p v-if="!availableTopics.length" class="footer-hint" role="status">
                            There are no questions for this level yet. Fill the bank in Settings, then Generation.
                        </p>
                    </form>
                </div>
            </main>
        </div>
    `,
    data() {
        return {
            levels: SENIORITY_LEVELS,
            counts: PRACTICE_COUNTS,
            level: 'mid',
            selectedTopics: [],
            count: PRACTICE_DEFAULT_COUNT,
            stats: null,
            loadingStats: false,
            statsError: '',
            starting: false,
            error: '',
            empty: false,
            emptyMessage: '',
            session: null,
            summaryShown: false,
            announcement: '',
            preselected: false,
            destroyed: false
        };
    },
    computed: {
        /** The 15 topics with how many questions the bank holds for the chosen level. */
        topics() {
            const level = this.stats && (this.stats.levels || []).find(l => l.level === this.level);
            const counts = {};
            ((level && level.topics) || []).forEach(t => { counts[t.topic] = t.count; });
            return PRACTICE_TOPICS.map(name => ({ name, count: counts[name] || 0 }));
        },
        availableTopics() {
            return this.topics.filter(t => t.count > 0);
        },
        allSelected() {
            return this.availableTopics.length > 0
                && this.availableTopics.every(t => this.selectedTopics.includes(t.name));
        },
        canStart() {
            return !this.starting && !!this.level && this.selectedTopics.length > 0;
        }
    },
    watch: {
        level() {
            // Keep only the topics that have questions at the new level.
            this.selectedTopics = this.selectedTopics.filter(name => this.availableTopics.some(t => t.name === name));
        }
    },
    methods: {
        countText(count) {
            if (count === 0) return 'no questions yet';
            return count === 1 ? '1 question' : `${count} questions`;
        },
        isSelected(name) {
            return this.selectedTopics.includes(name);
        },
        toggleAll(checked) {
            this.selectedTopics = checked ? this.availableTopics.map(t => t.name) : [];
        },
        /** Topics named in ?topic= (repeated or comma separated); unknown names are ignored. */
        topicsFromQuery() {
            const raw = this.$route.query.topic;
            const names = (Array.isArray(raw) ? raw : [raw]).filter(Boolean)
                .flatMap(v => String(v).split(',')).map(v => v.trim());
            return PRACTICE_TOPICS.filter(t => names.includes(t));
        },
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
        async loadStats() {
            this.loadingStats = true;
            this.statsError = '';
            try {
                const response = await fetch('/api/bank/stats', { credentials: 'include' });
                if (this.destroyed) return;
                if (response.status === 401) {
                    this.handleUnauthorized();
                    return;
                }
                if (!response.ok) {
                    this.statsError = await this.readMessage(response, 'Could not load the question bank.');
                    return;
                }
                this.stats = await response.json();
                if (this.destroyed) return;
                if (!this.preselected) {
                    // ?topic= picks the topics only on the first load; later reloads keep what the user chose.
                    this.preselected = true;
                    const wanted = this.topicsFromQuery();
                    this.selectedTopics = wanted.filter(name => this.availableTopics.some(t => t.name === name));
                }
            } catch (e) {
                console.error('Practice stats error:', e);
                if (!this.destroyed) this.statsError = 'Could not reach the server. Please try again.';
            } finally {
                if (!this.destroyed) {
                    this.loadingStats = false;
                    this.focusHeading();
                }
            }
        },
        async start() {
            if (!this.canStart) return;
            this.starting = true;
            this.error = '';
            this.empty = false;
            try {
                const response = await fetch('/api/practice/start', {
                    method: 'POST',
                    credentials: 'include',
                    headers: { 'Content-Type': 'application/json' },
                    body: JSON.stringify({
                        level: this.level,
                        // Every available topic selected means "all topics": an empty list.
                        topics: this.allSelected ? [] : this.selectedTopics,
                        count: this.count
                    })
                });
                if (this.destroyed) return;
                if (response.status === 401) {
                    this.handleUnauthorized();
                    return;
                }
                if (!response.ok) {
                    let body = null;
                    try {
                        body = await response.json();
                    } catch (e) {
                        // No JSON body: use the plain text below.
                    }
                    if (response.status === 409 && body && body.code === 'EMPTY') {
                        this.empty = true;
                        this.emptyMessage = body.message || '';
                    } else {
                        this.error = (body && body.message) || 'Could not start the practice session.';
                    }
                    return;
                }
                const body = await response.json();
                if (this.destroyed) return;
                if (!body || !Array.isArray(body.questions) || !body.questions.length) {
                    this.empty = true;
                    this.emptyMessage = '';
                    return;
                }
                this.summaryShown = false;
                this.announcement = '';
                this.session = body;
                if (body.message) {
                    // Set after the page has rendered, so the already present live region announces it.
                    this.$nextTick(() => {
                        if (!this.destroyed && this.session === body) this.announcement = body.message;
                    });
                }
            } catch (e) {
                console.error('Practice start error:', e);
                if (!this.destroyed) this.error = 'Could not reach the server. Please try again.';
            } finally {
                if (!this.destroyed) {
                    this.starting = false;
                    this.focusHeading();
                }
            }
        },
        /** Leave the finished (or replaced) session and show the setup form again; refresh the counts. */
        endSession() {
            this.session = null;
            this.summaryShown = false;
            this.announcement = '';
            this.error = '';
            this.loadStats();
        }
    },
    created() {
        this.loadStats();
    },
    unmounted() {
        this.destroyed = true;
    }
};
