// How many topics the dashboard feedback lists (weakest first); the rest are on the Learn from Mistakes page.
const DASHBOARD_FEEDBACK_TOPICS = 3;

const DashboardComponent = {
    components: { AppNavbar },
    template: `
        <div class="main-app">
            <app-navbar></app-navbar>

            <main class="content">
                <div class="container">
                    <div class="dashboard-header">
                        <h2>Dashboard</h2>
                        <p class="subtitle-text">Welcome to the Interviewer Platform</p>
                    </div>

                    <div class="dashboard-grid">
                        <div class="card-box">
                            <div class="card-icon">🎯</div>
                            <h3>Enter the Interview</h3>
                            <p>Choose your seniority level and start the assessment</p>
                            <button class="btn btn-primary btn-sm" @click="$router.push('/interview/seniority')">Enter the Interview</button>
                        </div>

                        <div class="card-box">
                            <div class="card-icon">📚</div>
                            <h3>Learn from Mistakes</h3>
                            <p>See your results by topic and get feedback on what to study next</p>
                            <button class="btn btn-primary btn-sm" @click="$router.push('/learn')">Review My Results</button>
                        </div>

                        <div class="card-box">
                            <div class="card-icon">🧠</div>
                            <h3>Practice</h3>
                            <p>Train on the topics you choose, with the explanation after every answer</p>
                            <button class="btn btn-primary btn-sm" @click="$router.push('/practice')">Start Practising</button>
                        </div>

                        <div class="card-box">
                            <div class="card-icon">🗂️</div>
                            <h3>Results History</h3>
                            <p>Reopen past assessments with every question, answer and grade</p>
                            <button class="btn btn-primary btn-sm" @click="$router.push('/results')">Open Results History</button>
                        </div>

                        <div class="card-box">
                            <div class="card-icon">📈</div>
                            <h3>Your Progress</h3>
                            <p>See how your points, topics and timing change over time</p>
                            <button class="btn btn-primary btn-sm" @click="$router.push('/progress')">See My Progress</button>
                        </div>

                        <div class="card-box">
                            <div class="card-icon">🔁</div>
                            <h3>Review mistakes</h3>
                            <p>Questions you missed come back on a schedule until they stick</p>
                            <p v-if="dueCount !== null" class="review-due-badge" role="status">{{ dueCount }} due</p>
                            <button class="btn btn-primary btn-sm" @click="$router.push('/review')">Review Mistakes</button>
                        </div>
                    </div>

                    <section class="info-section dashboard-feedback">
                        <div class="section-title-row">
                            <h3>Your Feedback</h3>
                            <router-link v-if="hasResults" to="/learn" class="link">See all topics →</router-link>
                        </div>

                        <p v-if="loading">Loading your feedback…</p>

                        <div v-else-if="error" class="alert alert-error"><span class="alert-icon">⚠️</span>{{ error }}</div>

                        <div v-else-if="!hasResults" class="feedback-empty">
                            <p>You haven't finished an assessment yet. Complete one and your feedback by topic will appear here.</p>
                            <button class="btn btn-primary btn-inline btn-sm" @click="$router.push('/interview/seniority')">Start an Assessment</button>
                        </div>

                        <template v-else>
                            <div class="feedback-overview">
                                <div class="feedback-score">
                                    <span class="stat-number">{{ averageText }}<span class="points-max"> / 100</span></span>
                                    <span class="stat-label">
                                        <template v-if="overview.gradedCount">
                                            average points over {{ overview.gradedCount }} graded
                                            {{ overview.gradedCount === 1 ? 'assessment' : 'assessments' }}
                                        </template>
                                        <template v-else>no graded assessment yet</template>
                                    </span>
                                </div>
                                <p class="summary-text">{{ overview.summary }}</p>
                            </div>

                            <ul class="feedback-topics">
                                <li v-for="t in topTopics" :key="t.topic" class="feedback-topic">
                                    <div class="feedback-topic-head">
                                        <span class="feedback-topic-name">{{ t.topic }}</span>
                                        <span class="status-badge" :class="'status-' + t.status.toLowerCase()">{{ statusLabels[t.status] }}</span>
                                        <span class="feedback-topic-percent">{{ t.percent }}%</span>
                                    </div>
                                    <div class="score-bar">
                                        <div class="score-fill" :class="'fill-' + t.status.toLowerCase()" :style="{ width: t.percent + '%' }"></div>
                                    </div>
                                    <p class="topic-feedback">{{ t.feedback }}</p>
                                </li>
                            </ul>
                        </template>
                    </section>
                </div>
            </main>
        </div>
    `,
    data() {
        return {
            statusLabels: TOPIC_STATUS_LABELS,
            loading: false,
            error: '',
            overview: null,
            dueCount: null,
            destroyed: false
        };
    },
    computed: {
        hasResults() {
            return !!this.overview && this.overview.assessmentCount > 0;
        },
        averageText() {
            return this.overview.averagePoints != null ? this.overview.averagePoints : '–';
        },
        topTopics() {
            // The API sorts topics weakest first, so these are the ones to work on.
            return this.overview.topics.slice(0, DASHBOARD_FEEDBACK_TOPICS);
        }
    },
    methods: {
        /** Number of review questions due; no number is shown if the request fails. */
        async loadDueCount() {
            try {
                const response = await fetch('/api/review/summary', { credentials: 'include' });
                if (!response.ok || this.destroyed) return;
                const body = await response.json();
                if (!this.destroyed && body && Number.isFinite(body.dueCount)) this.dueCount = body.dueCount;
            } catch (e) {
                // Silent: the card works without a number.
            }
        },
        async loadFeedback() {
            this.loading = true;
            this.error = '';
            try {
                const response = await fetch('/api/learning', { credentials: 'include' });
                if (response.status === 401) {
                    localStorage.removeItem('authenticated');
                    localStorage.removeItem('username');
                    this.$router.push('/login');
                    return;
                }
                if (!response.ok) {
                    this.error = 'Could not load your feedback.';
                    return;
                }
                this.overview = await response.json();
            } catch (e) {
                console.error('Dashboard feedback error:', e);
                this.error = 'Could not reach the server to load your feedback.';
            } finally {
                this.loading = false;
            }
        }
    },
    created() {
        this.loadFeedback();
        this.loadDueCount();
    },
    unmounted() {
        this.destroyed = true;
    }
};
