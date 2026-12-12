const TOPIC_STATUS_LABELS = { STRONG: 'Strong', PRACTICE: 'Needs practice', FOCUS: 'Focus area' };

const LearningComponent = {
    components: { AppNavbar },
    template: `
        <div class="main-app">
            <app-navbar></app-navbar>

            <main class="content">
                <div class="container learning">
                    <div class="dashboard-header">
                        <h2>Learn from Mistakes</h2>
                        <p class="subtitle-text">Your results by topic, with feedback on what to study next</p>
                    </div>

                    <div v-if="loading" class="info-section loading-box">
                        <div class="spinner"></div>
                        <p>Loading your results…</p>
                    </div>

                    <div v-else-if="error" class="info-section">
                        <div class="alert alert-error"><span class="alert-icon">⚠️</span>{{ error }}</div>
                        <div class="page-actions">
                            <button class="btn btn-secondary" @click="$router.push('/dashboard')">Back</button>
                            <button class="btn btn-primary btn-inline" @click="load">Try Again</button>
                        </div>
                    </div>

                    <div v-else-if="!hasResults" class="info-section empty-state">
                        <div class="card-icon">📚</div>
                        <h3>No results yet</h3>
                        <p>Finish an assessment and your results will appear here, grouped by topic.</p>
                        <button class="btn btn-primary btn-inline" @click="$router.push('/interview/seniority')">Start an Assessment</button>
                    </div>

                    <template v-else>
                        <div class="stats-grid learning-stats">
                            <div class="stat-item">
                                <span class="stat-number">{{ overview.assessmentCount }}</span>
                                <span class="stat-label">Assessments completed</span>
                            </div>
                            <div class="stat-item">
                                <span class="stat-number">{{ overview.questionCount }}</span>
                                <span class="stat-label">Questions answered</span>
                            </div>
                            <div class="stat-item">
                                <span class="stat-number">{{ averageText }}<span class="points-max"> / 100</span></span>
                                <span class="stat-label">Average points (graded assessments)</span>
                            </div>
                        </div>

                        <section class="info-section">
                            <h3>Feedback by Topic</h3>
                            <p class="summary-text">{{ overview.summary }}</p>
                            <div class="table-wrap">
                                <table class="topic-table">
                                    <thead>
                                        <tr>
                                            <th>Topic</th>
                                            <th>Score</th>
                                            <th>Feedback</th>
                                        </tr>
                                    </thead>
                                    <tbody>
                                        <tr v-for="t in overview.topics" :key="t.topic">
                                            <td class="topic-cell">{{ t.topic }}</td>
                                            <td class="score-cell">
                                                <div class="score-line">
                                                    <strong>{{ t.percent }}%</strong>
                                                    <span>{{ t.correct }} of {{ t.attempts }} correct</span>
                                                </div>
                                                <div class="score-bar">
                                                    <div class="score-fill" :class="'fill-' + t.status.toLowerCase()"
                                                         :style="{ width: t.percent + '%' }"></div>
                                                </div>
                                            </td>
                                            <td>
                                                <span class="status-badge" :class="'status-' + t.status.toLowerCase()">
                                                    {{ statusLabels[t.status] }}
                                                </span>
                                                <p class="topic-feedback">{{ t.feedback }}</p>
                                            </td>
                                        </tr>
                                    </tbody>
                                </table>
                            </div>
                        </section>
                    </template>

                    <div class="page-actions">
                        <button class="btn btn-secondary" @click="$router.push('/dashboard')">Back to Dashboard</button>
                    </div>
                </div>
            </main>
        </div>
    `,
    data() {
        return {
            statusLabels: TOPIC_STATUS_LABELS,
            loading: false,
            error: '',
            overview: null
        };
    },
    computed: {
        hasResults() {
            return !!this.overview && this.overview.assessmentCount > 0;
        },
        averageText() {
            return this.overview.averagePoints != null ? this.overview.averagePoints : '–';
        }
    },
    methods: {
        async load() {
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
                    this.error = 'Could not load your results. Please try again.';
                    return;
                }
                this.overview = await response.json();
            } catch (e) {
                console.error('Learning page error:', e);
                this.error = 'Could not reach the server. Please try again.';
            } finally {
                this.loading = false;
            }
        }
    },
    created() {
        this.load();
    }
};
