/**
 * Result panel: a modal with the graded code review or design question. It shows the question, the candidate's own
 * answer and every planted issue or rubric point with its verdict. All text is shown with {{ }} only, never v-html.
 *
 * Data comes from GET /api/assessment/results/{id}/review/{key} (key "review" or "design").
 */
const PANEL_VERDICTS = { COVERED: 'Found', PARTIAL: 'Partly', MISSED: 'Missed' };
const PANEL_PARTS = [
    { key: 'review', label: 'Code review' },
    { key: 'design', label: 'Design' }
];
const PANEL_FOCUSABLE = 'button:not([disabled]), a[href], input:not([disabled]), select:not([disabled]), '
    + 'textarea:not([disabled]), [tabindex]:not([tabindex="-1"])';

const ResultPanel = {
    props: {
        resultId: { type: [Number, String], required: true },
        initialKey: { type: String, required: true },
        // { review: 'done' | 'failed' | 'pending' | 'slow' | ..., design: ... } from the result page
        partsState: { type: Object, default: () => ({}) },
        // Parts already loaded for this result, by key; the page keeps them between openings.
        cached: { type: Object, default: () => ({}) }
    },
    emits: ['close', 'loaded'],
    template: `
        <div class="result-backdrop" @click.self="close">
            <div ref="dialog" class="result-dialog" role="dialog" tabindex="-1" aria-modal="true"
                 aria-labelledby="result-panel-title" @keydown="onKeydown">
                <div class="result-dialog-head">
                    <h3 id="result-panel-title">{{ heading }}</h3>
                    <button ref="closeBtn" type="button" class="btn btn-secondary btn-sm" @click="close">Close</button>
                </div>

                <div class="result-switch" role="group" aria-label="Choose the part to show">
                    <button v-for="p in parts" :key="p.key" type="button" class="btn btn-sm"
                            :class="activeKey === p.key ? 'btn-primary' : 'btn-secondary'"
                            :aria-pressed="activeKey === p.key ? 'true' : 'false'"
                            :disabled="isPending(p.key)" @click="show(p.key)">
                        {{ p.label }}<span v-if="isPending(p.key)" class="result-switch-note"> (grading...)</span>
                    </button>
                </div>

                <div class="sr-only" role="status" aria-live="polite" aria-atomic="true">{{ announcement }}</div>

                <div class="result-body">
                    <div v-if="loading" class="result-state">
                        <span class="spinner spinner-sm"></span>
                        <p>Loading the details...</p>
                    </div>

                    <div v-else-if="error" class="result-state">
                        <div class="alert alert-error">{{ error }}</div>
                        <button type="button" class="btn btn-secondary btn-sm"
                                @click="load(activeKey)">{{ errorStatus === 409 ? 'Check again' : 'Try again' }}</button>
                    </div>

                    <template v-else-if="data">
                        <div v-if="data.status === 'FAILED'" class="alert alert-warning" role="status">
                            This answer could not be graded automatically.
                        </div>

                        <template v-if="data.available === false">
                            <p class="evaluation-note">Details were not saved for this older result.</p>
                        </template>

                        <template v-else>
                            <section class="result-summary" aria-label="Summary">
                                <p v-if="data.status !== 'FAILED' && data.points != null" class="result-points">
                                    {{ data.points }}<span class="evaluation-max"> / {{ data.maxPoints }} points</span>
                                    <span v-if="data.score != null" class="result-score"> (score {{ data.score }}%)</span>
                                </p>
                                <p v-else-if="data.maxPoints != null" class="result-points">
                                    <span class="evaluation-max">Not graded, worth {{ data.maxPoints }} points</span>
                                </p>
                                <p v-if="coverage" class="evaluation-meta">{{ coverage }}</p>
                                <p v-if="data.feedback" class="evaluation-feedback">{{ data.feedback }}</p>
                            </section>

                            <section class="result-question" aria-label="Question">
                                <h4>{{ data.title }}</h4>
                                <p v-if="data.context">{{ data.context }}</p>
                                <p v-if="data.scenario">{{ data.scenario }}</p>
                                <template v-if="data.requirements && data.requirements.length">
                                    <h5>Requirements</h5>
                                    <ul class="requirements-list">
                                        <li v-for="(req, ri) in data.requirements" :key="ri">{{ req }}</li>
                                    </ul>
                                </template>
                            </section>

                            <section v-if="data.key === 'review' && data.aiPrompt" class="result-ai-prompt">
                                <h4 id="result-ai-prompt-title">The developer asked the AI assistant</h4>
                                <p class="prewrap ai-prompt" tabindex="0" aria-labelledby="result-ai-prompt-title">{{ data.aiPrompt }}</p>
                            </section>

                            <section v-if="data.code" class="result-code">
                                <h4 id="result-code-title">The code</h4>
                                <pre class="code-snippet code-numbered" tabindex="0" aria-labelledby="result-code-title"><code><span v-for="(line, li) in codeLines" :key="li" class="code-line" :class="lineClass(li + 1)"><span class="line-no" aria-hidden="true">{{ li + 1 }}</span><span v-if="lineTags(li + 1).length" class="sr-only">{{ lineTagText(li + 1) }}: </span>{{ line || ' ' }}<span v-if="lineTags(li + 1).length" class="issue-tag" aria-hidden="true">{{ lineTagText(li + 1) }}</span></span></code></pre>
                            </section>

                            <section v-if="data.items && data.items.length" class="result-items">
                                <h4>{{ data.key === 'review' ? 'Planted issues' : 'What a strong answer covers' }}</h4>
                                <ul class="result-item-list">
                                    <li v-for="(item, i) in data.items" :key="i" class="grading-item"
                                        :class="itemClass(item)">
                                        <div class="grading-item-head">
                                            <span class="verdict-chip">{{ verdictText(item) }}</span>
                                            <span class="grading-label">{{ itemTitle(item, i) }}</span>
                                            <span v-if="item.line" class="grading-weight">line {{ item.line }}</span>
                                            <span v-if="item.category" class="grading-weight">{{ categoryLabel(item.category) }}</span>
                                            <span v-if="item.weight > 1" class="grading-weight">weight {{ item.weight }}</span>
                                        </div>
                                        <p v-if="item.label" class="grading-label-detail">{{ item.label }}</p>
                                        <p>{{ item.text }}</p>
                                        <p v-if="data.key === 'review' && item.promptGap" class="grading-prompt-gap"><strong>Missing from the prompt:</strong> {{ item.promptGap }}</p>
                                        <p v-if="item.fix" class="grading-expected"><strong>Fix:</strong> {{ item.fix }}</p>
                                        <p v-if="item.note" class="grading-note">{{ item.note }}</p>
                                        <p v-if="item.earned != null" class="grading-note">
                                            Earned {{ item.earned }} of {{ item.weight }}
                                        </p>
                                    </li>
                                </ul>
                            </section>
                        </template>

                        <section v-if="data.answer" class="result-answer-block">
                            <h4 id="result-answer-title">{{ data.key === 'review' ? 'Your review' : 'Your design' }}</h4>
                            <pre class="prewrap result-answer" tabindex="0" aria-labelledby="result-answer-title">{{ data.answer }}</pre>
                        </section>
                        <p v-else class="evaluation-note">You did not write an answer for this part.</p>
                    </template>
                </div>
            </div>
        </div>
    `,
    data() {
        return {
            parts: PANEL_PARTS,
            activeKey: this.initialKey,
            loading: false,
            error: '',
            errorStatus: 0,
            requestId: 0,
            destroyed: false
        };
    },
    computed: {
        data() {
            return this.cached[this.activeKey] || null;
        },
        /** Text for the one always-present live region: loading, or the error (409 = still grading). */
        announcement() {
            if (this.loading) return 'Loading the details...';
            return this.error || '';
        },
        heading() {
            const d = this.data;
            if (!d || d.available === false || !d.title) return 'Result details';
            return (d.key === 'design' ? 'Design: ' : 'Review: ') + d.title;
        },
        codeLines() {
            return this.data && this.data.code ? this.data.code.split(/\r?\n/) : [];
        },
        /** Line number (1-based) to the numbers of the items that point at it. */
        lineMap() {
            const map = {};
            const items = this.data && this.data.items ? this.data.items : [];
            items.forEach((item, i) => {
                if (item.line) (map[item.line] = map[item.line] || []).push(i);
            });
            return map;
        },
        coverage() {
            const items = this.data && this.data.items ? this.data.items : [];
            if (!items.length || items.every(i => !i.verdict)) return '';
            const found = items.filter(i => i.verdict === 'COVERED').length;
            const partly = items.filter(i => i.verdict === 'PARTIAL').length;
            const noun = this.data.key === 'review' ? 'issues found' : 'points covered';
            return `${found} of ${items.length} ${noun}` + (partly ? `, ${partly} partly` : '');
        }
    },
    methods: {
        categoryLabel(category) {
            const labels = { API_MISUSE: 'API misuse', EDGE_CASE: 'Edge case' };
            return labels[category] || String(category).replace(/_/g, ' ').toLowerCase();
        },
        isPending(key) {
            const state = this.partsState[key];
            return state === 'pending' || state === 'slow';
        },
        show(key) {
            if (key === this.activeKey || this.isPending(key)) return;
            this.activeKey = key;
            this.fetchIfNeeded();
        },
        fetchIfNeeded() {
            this.error = '';
            this.errorStatus = 0;
            this.loading = false;
            this.requestId++;
            if (!this.cached[this.activeKey]) this.load(this.activeKey);
        },
        async load(key) {
            const id = ++this.requestId;
            this.loading = true;
            this.error = '';
            this.errorStatus = 0;
            try {
                const response = await fetch(`/api/assessment/results/${this.resultId}/review/${key}`, {
                    credentials: 'include'
                });
                if (this.destroyed || id !== this.requestId) return;
                if (response.status === 401) {
                    localStorage.removeItem('authenticated');
                    localStorage.removeItem('username');
                    this.$router.push('/login');
                    return;
                }
                if (response.ok) {
                    const body = await response.json();
                    if (this.destroyed || id !== this.requestId) return;
                    this.$emit('loaded', { key, data: body });
                } else {
                    let message = '';
                    try {
                        message = (await response.json()).message || '';
                    } catch (e) {
                        // No JSON body: use the plain text below.
                    }
                    if (this.destroyed || id !== this.requestId) return;
                    this.errorStatus = response.status;
                    this.error = message || 'Could not load the details.';
                }
            } catch (e) {
                console.error('Result panel error:', e);
                if (this.destroyed || id !== this.requestId) return;
                this.errorStatus = 0;
                this.error = 'Could not reach the server. Please try again.';
            }
            if (id === this.requestId) this.loading = false;
        },
        verdictText(item) {
            return item.verdict ? (PANEL_VERDICTS[item.verdict] || item.verdict) : 'Not graded';
        },
        itemClass(item) {
            return item.verdict ? 'verdict-' + item.verdict.toLowerCase() : 'verdict-ungraded';
        },
        itemTitle(item, i) {
            return (this.data.key === 'review' ? 'Issue ' : 'Point ') + (i + 1);
        },
        lineTags(lineNo) {
            return this.lineMap[lineNo] || [];
        },
        lineTagText(lineNo) {
            const tags = this.lineTags(lineNo).map(i => i + 1);
            return (tags.length > 1 ? 'Issues ' : 'Issue ') + tags.join(', ');
        },
        lineClass(lineNo) {
            const tags = this.lineTags(lineNo);
            if (!tags.length) return '';
            const verdict = this.data.items[tags[0]].verdict;
            return ['code-line-flagged', verdict ? 'verdict-' + verdict.toLowerCase() : 'verdict-ungraded'];
        },
        close() {
            this.$emit('close');
        },
        onKeydown(event) {
            if (event.key === 'Escape') {
                event.preventDefault();
                event.stopPropagation();
                this.close();
                return;
            }
            if (event.key !== 'Tab') return;
            const dialog = this.$refs.dialog;
            const focusable = Array.from(dialog.querySelectorAll(PANEL_FOCUSABLE));
            if (!focusable.length) {
                event.preventDefault();
                return;
            }
            const first = focusable[0];
            const last = focusable[focusable.length - 1];
            const active = document.activeElement;
            if (event.shiftKey && (active === first || !dialog.contains(active))) {
                event.preventDefault();
                last.focus();
            } else if (!event.shiftKey && (active === last || !dialog.contains(active))) {
                event.preventDefault();
                first.focus();
            }
        }
    },
    mounted() {
        this.$refs.closeBtn.focus();
        this.fetchIfNeeded();
    },
    unmounted() {
        this.destroyed = true;
        this.requestId++;
    }
};
