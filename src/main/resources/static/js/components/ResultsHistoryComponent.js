/**
 * Results history: a table of the user's past assessments, newest first, each with a link to its detail page.
 *
 * Data comes from GET /api/learning/results. Every number is shown as text; the status of a part is always a word
 * ("pending", "could not be graded"), never only a colour. All text is shown with {{ }} only, never v-html.
 */
const RESULT_PART_LABELS = { review: 'Code review', design: 'Design', coding: 'Coding', coding2: 'Coding 2' };

/** "Dec 20, 2026, 10:00 AM" in the user's own time zone; '' for a missing or bad date. */
function formatResultDate(iso) {
    if (!iso) return '';
    const date = new Date(iso);
    if (isNaN(date.getTime())) return '';
    return date.toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'short' });
}

/** The text for one graded part: "21 / 30", "Pending" or "Could not be graded". */
function resultPartText(part) {
    if (!part) return 'Not part of this assessment';
    if (part.status === 'DONE' && part.points != null) return `${part.points} / ${part.maxPoints}`;
    if (part.status === 'FAILED') return 'Could not be graded';
    return 'Pending';
}

const ResultsHistoryComponent = {
    components: { AppNavbar },
    template: `
        <div class="main-app">
            <app-navbar></app-navbar>

            <main class="content">
                <div class="container learning">
                    <div class="dashboard-header">
                        <h2 ref="heading" tabindex="-1">Results History</h2>
                        <p class="subtitle-text">Your past assessments. Open one to see every question and your graded answers.</p>
                    </div>

                    <div v-if="loading" class="info-section loading-box" role="status">
                        <div class="spinner"></div>
                        <p>Loading your results…</p>
                    </div>

                    <div v-else-if="error" class="info-section">
                        <div class="alert alert-error" role="alert"><span class="alert-icon">⚠️</span>{{ error }}</div>
                        <div class="page-actions">
                            <button type="button" class="btn btn-secondary" @click="$router.push('/dashboard')">Back</button>
                            <button type="button" class="btn btn-primary btn-inline" @click="load">Try Again</button>
                        </div>
                    </div>

                    <div v-else-if="!results.length" class="info-section empty-state">
                        <div class="card-icon">🗂️</div>
                        <h3>No results yet</h3>
                        <p>Finish an assessment and it will be listed here.</p>
                        <button type="button" class="btn btn-primary btn-inline"
                                @click="$router.push('/interview/seniority')">Start an Assessment</button>
                    </div>

                    <section v-else class="info-section">
                        <div class="table-wrap">
                            <table class="topic-table results-table">
                                <caption>Your past assessments, newest first</caption>
                                <thead>
                                    <tr>
                                        <th scope="col">Date</th>
                                        <th scope="col">Level</th>
                                        <th scope="col">Multiple choice</th>
                                        <th scope="col">Code review</th>
                                        <th scope="col">Design</th>
                                        <th scope="col">Total</th>
                                        <th scope="col"><span class="sr-only">Open</span></th>
                                    </tr>
                                </thead>
                                <tbody>
                                    <tr v-for="r in results" :key="r.id">
                                        <th scope="row" class="results-date">{{ dateText(r) }}</th>
                                        <td>{{ r.levelLabel || r.level }}</td>
                                        <td>
                                            {{ r.correctCount }} / {{ r.totalCount }} correct
                                            <span class="results-sub">{{ r.multipleChoicePoints }} / {{ r.multipleChoiceMaxPoints }} points</span>
                                        </td>
                                        <td>{{ partText(r, 'review') }}</td>
                                        <td>{{ partText(r, 'design') }}</td>
                                        <td>
                                            <strong>{{ totalText(r) }}</strong>
                                            <span v-for="p in olderParts(r)" :key="p.key" class="results-sub">
                                                {{ partLabel(p.key) }}: {{ partText(r, p.key) }}
                                            </span>
                                        </td>
                                        <td>
                                            <router-link :to="'/results/' + r.id" class="btn btn-secondary btn-sm results-open"
                                                         :aria-label="'Open the ' + (r.levelLabel || r.level) + ' assessment from ' + dateText(r)">Open</router-link>
                                        </td>
                                    </tr>
                                </tbody>
                            </table>
                        </div>
                    </section>
                </div>
            </main>
        </div>
    `,
    data() {
        return {
            loading: false,
            error: '',
            results: [],
            destroyed: false
        };
    },
    methods: {
        dateText(r) {
            return formatResultDate(r.completedAt) || 'Unknown date';
        },
        partLabel(key) {
            return RESULT_PART_LABELS[key] || key;
        },
        findPart(r, key) {
            return (r.parts || []).find(p => p.key === key) || null;
        },
        partText(r, key) {
            return resultPartText(this.findPart(r, key));
        },
        /** Parts of the older layouts (coding questions), which have no column of their own. */
        olderParts(r) {
            return (r.parts || []).filter(p => p.key !== 'review' && p.key !== 'design');
        },
        totalText(r) {
            if (r.totalPoints != null) return `${r.totalPoints} / ${r.maxPoints}`;
            const pending = (r.parts || []).some(p => p.status === 'PENDING');
            return pending ? 'Pending' : 'Not available';
        },
        async load() {
            this.loading = true;
            this.error = '';
            try {
                const response = await fetch('/api/learning/results', { credentials: 'include' });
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
                    this.error = message || 'Could not load your results.';
                    return;
                }
                const body = await response.json();
                if (this.destroyed) return;
                this.results = Array.isArray(body) ? body : [];
            } catch (e) {
                console.error('Results history error:', e);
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
