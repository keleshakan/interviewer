/**
 * Progress page: points over time, accuracy per topic and time per section.
 *
 * Data comes from GET /api/learning/trends. Charts are hand-written SVG and CSS bars (no chart library). Every chart
 * has a real table in a <details> as its text alternative, series are told apart by marker shape and line style as
 * well as colour, and the trend is always a word. All text is shown with {{ }} only, never v-html.
 */

// Chart geometry (SVG user units; the SVG scales with its container).
const PROGRESS_CHART = { width: 640, height: 260, left: 44, right: 16, top: 16, bottom: 34 };
// Review and design are graded out of 30 points each; the chart shows them as a share of that.
const PROGRESS_PART_MAX = 30;
// How many of the latest assessments the time bars show.
const PROGRESS_TIME_COUNT = 10;
const PROGRESS_TREND_LABELS = {
    UP: 'Improving', DOWN: 'Declining', FLAT: 'Steady', NONE: 'Not enough data'
};
const PROGRESS_TREND_ARROWS = { UP: '↑', DOWN: '↓', FLAT: '→', NONE: '' };
const PROGRESS_SECTIONS = [
    { key: 'multipleChoice', label: 'Multiple choice' },
    { key: 'codeReview', label: 'Code review' },
    { key: 'design', label: 'Design' }
];

/** "15 min 20 s", "45 s" or "–" for a missing value. */
function formatDuration(seconds) {
    if (seconds == null || isNaN(seconds)) return '–';
    const s = Math.max(0, Math.round(seconds));
    const min = Math.floor(s / 60);
    const sec = s % 60;
    if (min === 0) return `${sec} s`;
    return sec === 0 ? `${min} min` : `${min} min ${sec} s`;
}

const ProgressComponent = {
    components: { AppNavbar },
    template: `
        <div class="main-app">
            <app-navbar></app-navbar>

            <main class="content">
                <div class="container learning">
                    <div class="dashboard-header">
                        <h2 ref="heading" tabindex="-1">Your Progress</h2>
                        <p class="subtitle-text">How your points, topics and timing change from one assessment to the next.</p>
                    </div>

                    <div v-if="loading" class="info-section loading-box" role="status">
                        <div class="spinner"></div>
                        <p>Loading your progress…</p>
                    </div>

                    <div v-else-if="error" class="info-section">
                        <div class="alert alert-error" role="alert"><span class="alert-icon">⚠️</span>{{ error }}</div>
                        <div class="page-actions">
                            <button type="button" class="btn btn-secondary" @click="$router.push('/dashboard')">Back</button>
                            <button type="button" class="btn btn-primary btn-inline" @click="load">Try Again</button>
                        </div>
                    </div>

                    <div v-else-if="!assessments.length" class="info-section empty-state">
                        <div class="card-icon">📈</div>
                        <h3>No progress yet</h3>
                        <p>Finish an assessment to see your progress.</p>
                        <button type="button" class="btn btn-primary btn-inline"
                                @click="$router.push('/interview/seniority')">Start an Assessment</button>
                    </div>

                    <template v-else>
                        <section class="info-section" aria-labelledby="progress-points-h">
                            <h3 id="progress-points-h">Points over time</h3>
                            <p v-if="assessments.length < 2" class="summary-text">
                                One assessment so far, so there is no line to draw yet. Total points:
                                {{ pointsText(assessments[0].totalPoints) }} / 100. Finish another to see a trend.
                            </p>
                            <template v-else>
                                <p class="summary-text">{{ pointsSummary }}</p>
                                <ul class="chart-legend" aria-label="Chart legend">
                                    <li v-for="s in pointSeries" :key="s.key">
                                        <svg width="26" height="14" viewBox="0 0 26 14" aria-hidden="true" focusable="false">
                                            <line x1="0" y1="7" x2="26" y2="7" :class="'chart-line ' + s.cls" :stroke-dasharray="s.dash"></line>
                                            <path :d="markerPath(s.shape, 13, 7, 4.5)" :class="'chart-marker ' + s.cls"></path>
                                        </svg>
                                        {{ s.label }}
                                    </li>
                                </ul>
                                <div class="chart-box">
                                    <svg class="chart-svg" :viewBox="'0 0 ' + chart.width + ' ' + chart.height"
                                         role="img" :aria-label="pointsSummary">
                                        <g v-for="t in yTicks" :key="'y' + t">
                                            <line :x1="chart.left" :x2="chart.width - chart.right" :y1="yFor(t)" :y2="yFor(t)" class="chart-grid"></line>
                                            <text :x="chart.left - 6" :y="yFor(t) + 4" text-anchor="end" class="chart-text">{{ t }}</text>
                                        </g>
                                        <text v-for="i in xLabelIndexes" :key="'x' + i" :x="xFor(i)" :y="chart.height - 12"
                                              text-anchor="middle" class="chart-text">{{ i + 1 }}</text>
                                        <g v-for="s in pointSeries" :key="s.key">
                                            <polyline v-for="(run, ri) in s.runs" :key="ri" :points="run" fill="none"
                                                      :class="'chart-line ' + s.cls" :stroke-dasharray="s.dash"></polyline>
                                            <path v-for="p in s.points" :key="p.index" :d="markerPath(s.shape, xFor(p.index), yFor(p.value), 5)"
                                                  :class="'chart-marker ' + s.cls"></path>
                                        </g>
                                    </svg>
                                    <p class="chart-axis-note">Assessment number, oldest first. Scale: 0 to 100 percent of the available points.</p>
                                </div>
                            </template>
                            <details class="chart-data">
                                <summary>Show data as a table</summary>
                                <div class="table-wrap">
                                    <table class="topic-table">
                                        <caption>Points per assessment, oldest first</caption>
                                        <thead>
                                            <tr>
                                                <th scope="col">No.</th>
                                                <th scope="col">Date</th>
                                                <th scope="col">Level</th>
                                                <th scope="col">Multiple choice</th>
                                                <th scope="col">Code review (of 30)</th>
                                                <th scope="col">Design (of 30)</th>
                                                <th scope="col">Total (of 100)</th>
                                            </tr>
                                        </thead>
                                        <tbody>
                                            <tr v-for="(a, i) in assessments" :key="a.resultId">
                                                <th scope="row">{{ i + 1 }}</th>
                                                <td>{{ dateText(a.completedAt) }}</td>
                                                <td>{{ levelText(a.level) }}</td>
                                                <td>{{ a.mcCorrect }} / {{ a.mcTotal }} correct, {{ pointsText(a.mcPoints) }} points</td>
                                                <td>{{ pointsText(a.reviewPoints) }}</td>
                                                <td>{{ pointsText(a.designPoints) }}</td>
                                                <td>{{ pointsText(a.totalPoints) }}</td>
                                            </tr>
                                        </tbody>
                                    </table>
                                </div>
                            </details>
                            <p class="results-sub">Levels are not filtered: a junior and a senior assessment are not directly comparable.</p>
                        </section>

                        <section class="info-section" aria-labelledby="progress-topics-h">
                            <h3 id="progress-topics-h">Topics</h3>
                            <p v-if="!topics.length" class="summary-text">No topic has an answered question yet.</p>
                            <template v-else>
                                <p class="summary-text">Weakest topics first. The line shows your running accuracy after each assessment that had the topic. A trend needs at least 8 answered questions.</p>
                                <div class="table-wrap">
                                    <table class="topic-table">
                                        <caption>Accuracy per topic</caption>
                                        <thead>
                                            <tr>
                                                <th scope="col">Topic</th>
                                                <th scope="col">Attempts</th>
                                                <th scope="col">Accuracy</th>
                                                <th scope="col">Trend</th>
                                                <th scope="col">Over time</th>
                                            </tr>
                                        </thead>
                                        <tbody>
                                            <tr v-for="t in topics" :key="t.topic">
                                                <th scope="row" class="results-date">{{ t.topic }}</th>
                                                <td>{{ t.attempts }}</td>
                                                <td>{{ t.accuracy }}%</td>
                                                <td>
                                                    <span class="trend-arrow" aria-hidden="true">{{ trendArrow(t.trend) }}</span>
                                                    {{ trendLabel(t.trend) }}
                                                </td>
                                                <td>
                                                    <svg class="sparkline" viewBox="0 0 84 26" role="img" :aria-label="sparkLabel(t)">
                                                        <polyline v-if="sparkPoints(t).length > 1" :points="sparkPoints(t).join(' ')"
                                                                  fill="none" class="chart-line series-total"></polyline>
                                                        <circle v-for="(p, i) in sparkPoints(t)" :key="i"
                                                                :cx="p.split(',')[0]" :cy="p.split(',')[1]" r="2.5" class="chart-marker series-total"></circle>
                                                    </svg>
                                                </td>
                                            </tr>
                                        </tbody>
                                    </table>
                                </div>
                            </template>
                        </section>

                        <section class="info-section" aria-labelledby="progress-time-h">
                            <h3 id="progress-time-h">Time per section</h3>
                            <p class="summary-text">{{ averageText }}</p>
                            <p class="results-sub">Last {{ timeRows.length }} {{ timeRows.length === 1 ? 'assessment' : 'assessments' }}, oldest first.</p>
                            <ul class="time-list">
                                <li v-for="row in timeRows" :key="row.resultId" class="time-item">
                                    <span class="time-title">{{ row.title }}</span>
                                    <div v-for="s in sections" :key="s.key" class="time-row">
                                        <span class="time-label">{{ s.label }}</span>
                                        <div class="time-track" aria-hidden="true">
                                            <div class="time-fill" :class="'time-' + s.key" :style="{ width: barWidth(row.seconds[s.key]) + '%' }"></div>
                                        </div>
                                        <span class="time-value">{{ durationText(row.seconds[s.key]) }}</span>
                                    </div>
                                </li>
                            </ul>
                            <details class="chart-data">
                                <summary>Show data as a table</summary>
                                <div class="table-wrap">
                                    <table class="topic-table">
                                        <caption>Time used per section</caption>
                                        <thead>
                                            <tr>
                                                <th scope="col">Assessment</th>
                                                <th v-for="s in sections" :key="s.key" scope="col">{{ s.label }}</th>
                                            </tr>
                                        </thead>
                                        <tbody>
                                            <tr v-for="row in timeRows" :key="row.resultId">
                                                <th scope="row" class="results-date">{{ row.title }}</th>
                                                <td v-for="s in sections" :key="s.key">{{ durationText(row.seconds[s.key]) }}</td>
                                            </tr>
                                        </tbody>
                                    </table>
                                </div>
                            </details>
                        </section>
                    </template>
                </div>
            </main>
        </div>
    `,
    data() {
        return {
            loading: false,
            error: '',
            trends: null,
            chart: PROGRESS_CHART,
            sections: PROGRESS_SECTIONS,
            destroyed: false
        };
    },
    computed: {
        assessments() {
            return this.trends && Array.isArray(this.trends.assessments) ? this.trends.assessments : [];
        },
        topics() {
            return this.trends && Array.isArray(this.trends.topics) ? this.trends.topics : [];
        },
        yTicks() {
            return [0, 25, 50, 75, 100];
        },
        /** Indexes that get an x label: all of them up to 10 assessments, then every 5th and the last. */
        xLabelIndexes() {
            const n = this.assessments.length;
            const out = [];
            for (let i = 0; i < n; i++) {
                if (n <= 10 || (i + 1) % 5 === 0 || i === n - 1) out.push(i);
            }
            return out;
        },
        /** The series to draw. A null value is skipped, which splits the line into runs. */
        pointSeries() {
            const defs = [
                { key: 'total', label: 'Total points', cls: 'series-total', shape: 'circle', dash: null,
                    value: a => a.totalPoints },
                { key: 'review', label: 'Code review (share of 30)', cls: 'series-review', shape: 'square', dash: '6 4',
                    value: a => a.reviewPoints == null ? null : a.reviewPoints / PROGRESS_PART_MAX * 100 },
                { key: 'design', label: 'Design (share of 30)', cls: 'series-design', shape: 'triangle', dash: '2 3',
                    value: a => a.designPoints == null ? null : a.designPoints / PROGRESS_PART_MAX * 100 }
            ];
            const series = [];
            for (const d of defs) {
                const points = [];
                const runs = [];
                let run = [];
                this.assessments.forEach((a, index) => {
                    const v = d.value(a);
                    if (v == null) {
                        if (run.length > 1) runs.push(run.join(' '));
                        run = [];
                        return;
                    }
                    points.push({ index, value: v });
                    run.push(this.xFor(index).toFixed(1) + ',' + this.yFor(v).toFixed(1));
                });
                if (run.length > 1) runs.push(run.join(' '));
                if (points.length) series.push({ ...d, points, runs });
            }
            return series;
        },
        pointsSummary() {
            const graded = this.assessments.filter(a => a.totalPoints != null);
            const n = this.assessments.length;
            if (graded.length < 2) {
                return `${n} assessments so far. Total points are shown once at least two are graded.`;
            }
            return `Total points went from ${graded[0].totalPoints} to ${graded[graded.length - 1].totalPoints} over ${n} assessments.`;
        },
        timeRows() {
            const all = this.assessments;
            const start = Math.max(0, all.length - PROGRESS_TIME_COUNT);
            return all.slice(start).map((a, i) => ({
                resultId: a.resultId,
                title: `No. ${start + i + 1}, ${this.dateText(a.completedAt) || 'unknown date'}`,
                seconds: a.seconds || {}
            }));
        },
        maxSeconds() {
            let max = 0;
            for (const row of this.timeRows) {
                for (const s of PROGRESS_SECTIONS) {
                    const v = row.seconds[s.key];
                    if (v != null && v > max) max = v;
                }
            }
            return max;
        },
        averageText() {
            const avg = this.trends && this.trends.averageSeconds;
            if (!avg || PROGRESS_SECTIONS.every(s => avg[s.key] == null)) return 'No time data yet.';
            return 'Average time: ' + PROGRESS_SECTIONS
                .map(s => `${s.label.toLowerCase()} ${formatDuration(avg[s.key])}`).join(', ') + '.';
        }
    },
    methods: {
        xFor(i) {
            const c = this.chart;
            const n = this.assessments.length;
            if (n < 2) return c.left;
            return c.left + i * (c.width - c.left - c.right) / (n - 1);
        },
        yFor(value) {
            const c = this.chart;
            return c.height - c.bottom - Math.max(0, Math.min(100, value)) / 100 * (c.height - c.top - c.bottom);
        },
        /** SVG path of a marker centred on (x, y): circle, square or triangle. */
        markerPath(shape, x, y, r) {
            if (shape === 'square') {
                return `M${x - r},${y - r}h${2 * r}v${2 * r}h${-2 * r}z`;
            }
            if (shape === 'triangle') {
                return `M${x},${y - r * 1.15}L${x + r * 1.1},${y + r * 0.85}L${x - r * 1.1},${y + r * 0.85}z`;
            }
            return `M${x - r},${y}a${r},${r} 0 1,0 ${2 * r},0a${r},${r} 0 1,0 ${-2 * r},0z`;
        },
        pointsText(v) {
            return v == null ? 'not graded' : v;
        },
        levelText(level) {
            if (!level) return '';
            const s = String(level).toLowerCase();
            return s.charAt(0).toUpperCase() + s.slice(1);
        },
        dateText(iso) {
            return formatResultDate(iso);
        },
        durationText(seconds) {
            return seconds == null ? 'no data' : formatDuration(seconds);
        },
        barWidth(seconds) {
            if (seconds == null || !this.maxSeconds) return 0;
            return Math.max(2, Math.round(seconds / this.maxSeconds * 100));
        },
        trendLabel(trend) {
            return PROGRESS_TREND_LABELS[trend] || PROGRESS_TREND_LABELS.NONE;
        },
        trendArrow(trend) {
            return PROGRESS_TREND_ARROWS[trend] || '';
        },
        /** "x,y" strings for the sparkline of one topic. */
        sparkPoints(t) {
            const series = Array.isArray(t.series) ? t.series : [];
            return series.map((p, i) => {
                const x = series.length < 2 ? 42 : 4 + i * 76 / (series.length - 1);
                const y = 22 - Math.max(0, Math.min(100, p.percent)) / 100 * 20;
                return x.toFixed(1) + ',' + y.toFixed(1);
            });
        },
        sparkLabel(t) {
            const series = Array.isArray(t.series) ? t.series : [];
            if (!series.length) return 'No running accuracy yet';
            if (series.length < 2) return `Running accuracy ${series[0].percent} percent`;
            return `Running accuracy ${series[0].percent} to ${series[series.length - 1].percent} percent`;
        },
        async load() {
            this.loading = true;
            this.error = '';
            try {
                const response = await fetch('/api/learning/trends', { credentials: 'include' });
                if (this.destroyed) return;
                if (response.status === 401) {
                    localStorage.removeItem('authenticated');
                    localStorage.removeItem('username');
                    this.$router.push('/login');
                    return;
                }
                if (!response.ok) {
                    let message = '';
                    try {
                        message = (await response.json()).message || '';
                    } catch (e) {
                        // No JSON body: use the plain text below.
                    }
                    this.error = message || 'Could not load your progress.';
                    return;
                }
                const body = await response.json();
                if (this.destroyed) return;
                this.trends = body;
            } catch (e) {
                console.error('Progress error:', e);
                if (this.destroyed) return;
                this.error = 'Could not reach the server. Please try again.';
            } finally {
                if (!this.destroyed) {
                    this.loading = false;
                    this.$nextTick(() => {
                        if (this.$refs.heading) this.$refs.heading.focus();
                    });
                }
            }
        }
    },
    created() {
        this.load();
    },
    unmounted() {
        this.destroyed = true;
    }
};
