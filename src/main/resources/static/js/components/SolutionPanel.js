const SOLUTION_LABELS = { coding: 'Coding 1', coding2: 'Coding 2' };
const SOLUTION_FOCUSABLE = 'button:not([disabled]), textarea, a[href], [tabindex]:not([tabindex="-1"])';

/**
 * Modal dialog that shows the problem, the candidate's code and the model-written reference solution of the
 * coding questions of one finished result. Everything comes from GET /api/assessment/results/{id}/solutions;
 * the page never keeps solutions before the candidate asks for them.
 * Props: resultId, initialKey ('coding' or 'coding2'), cached (the parent's copy of the list, or null).
 * Emits: close, loaded (the list, so the parent can keep it).
 */
const SolutionPanel = {
    components: { CodeEditor },
    props: {
        resultId: { type: [Number, String], required: true },
        initialKey: { type: String, default: 'coding' },
        cached: { type: Array, default: null }
    },
    emits: ['close', 'loaded'],
    template: `
        <div class="solution-backdrop" @mousedown.self="close">
            <div ref="dialog" class="solution-dialog" role="dialog" aria-modal="true" tabindex="-1"
                 aria-labelledby="solution-title" @keydown="onKeydown">
                <div class="solution-header">
                    <h3 id="solution-title">{{ title }}</h3>
                    <div v-if="solutions && solutions.length > 1" class="solution-switch" role="group"
                         aria-label="Choose a coding question">
                        <button v-for="s in solutions" :key="s.key" type="button" class="btn btn-secondary btn-sm"
                                :class="{ 'solution-switch-active': s.key === selected }"
                                :aria-pressed="s.key === selected ? 'true' : 'false'"
                                @click="selected = s.key">{{ labelOf(s.key) }}</button>
                    </div>
                    <button ref="closeBtn" type="button" class="btn btn-secondary btn-sm" @click="close">Close</button>
                </div>

                <div class="solution-body">
                    <div v-if="loading" class="solution-state" role="status" aria-live="polite">
                        <span class="spinner spinner-sm"></span>
                        <p>Loading the solution...</p>
                    </div>

                    <div v-else-if="error" class="alert alert-error" role="alert">
                        <p>{{ error }}</p>
                        <button v-if="!pending" type="button" class="btn btn-secondary btn-sm" @click="load">Try again</button>
                        <button v-else type="button" class="btn btn-secondary btn-sm" @click="load">Check again</button>
                    </div>

                    <p v-else-if="!current" class="solution-note">No solution is available for this question.</p>

                    <template v-else>
                        <section v-if="current.available && current.problem" class="solution-problem"
                                 aria-label="Problem">
                            <div class="problem-title">
                                <h4>{{ current.problem.title }}</h4>
                                <span v-if="current.problem.difficulty" class="difficulty-chip"
                                      :class="'difficulty-' + String(current.problem.difficulty).toLowerCase()">{{ current.problem.difficulty }}</span>
                            </div>
                            <p class="prewrap">{{ current.problem.description }}</p>
                            <div v-for="(example, ei) in (current.problem.examples || [])" :key="ei" class="example-block">
                                <p class="label">Example {{ ei + 1 }}</p>
                                <pre class="example-line"><span class="example-key">Input:</span> {{ example.input }}</pre>
                                <pre class="example-line"><span class="example-key">Output:</span> {{ example.output }}</pre>
                            </div>
                            <template v-if="current.problem.constraints">
                                <p class="label">Constraints</p>
                                <p class="prewrap constraints">{{ current.problem.constraints }}</p>
                            </template>
                        </section>
                        <p v-else class="solution-note">The solution was not saved for this older result.</p>

                        <p v-if="current.testsTotal" class="evaluation-meta">
                            Tests passed: {{ current.testsPassed }} / {{ current.testsTotal }}
                        </p>
                        <p v-if="current.status === 'FAILED'" class="evaluation-meta">Not graded</p>

                        <div class="solution-columns">
                            <div class="solution-col">
                                <label class="label" :for="'solution-mine-' + current.key">Your code</label>
                                <p v-if="!hasText(current.yourCode)" class="solution-note">You did not write any code.</p>
                                <code-editor v-else :id="'solution-mine-' + current.key"
                                             :model-value="current.yourCode" readonly></code-editor>
                            </div>
                            <div class="solution-col">
                                <div class="solution-col-head">
                                    <label class="label" :for="'solution-ref-' + current.key">Reference</label>
                                    <button v-if="hasText(current.referenceSolution)" type="button"
                                            class="btn btn-secondary btn-sm" @click="copyReference">Copy</button>
                                    <span class="sr-only" role="status" aria-live="polite">{{ copied ? 'Copied' : '' }}</span>
                                </div>
                                <p v-if="!current.available" class="solution-note">
                                    No reference solution is available for this older result.
                                </p>
                                <p v-else-if="!hasText(current.referenceSolution)" class="solution-note">
                                    No reference solution is available for this question.
                                </p>
                                <template v-else>
                                    <p v-if="current.verified === false" class="alert alert-warning solution-unverified">
                                        This solution was not checked by running it.
                                    </p>
                                    <code-editor :id="'solution-ref-' + current.key"
                                                 :model-value="current.referenceSolution" readonly></code-editor>
                                </template>
                            </div>
                        </div>

                        <p class="solution-note">
                            Model-written reference solution, one of many valid approaches. Yours may be correct even
                            if it looks different.
                        </p>
                    </template>
                </div>
            </div>
        </div>
    `,
    data() {
        return {
            solutions: this.cached || null,
            selected: this.initialKey,
            loading: false,
            error: '',
            // The server said 409: grading is not finished yet.
            pending: false,
            copied: false,
            copiedTimer: null,
            opener: null,
            requestId: 0
        };
    },
    computed: {
        current() {
            return (this.solutions || []).find(s => s.key === this.selected) || null;
        },
        title() {
            if (this.current && this.current.available && this.current.problem && this.current.problem.title) {
                return 'Solution: ' + this.current.problem.title;
            }
            return 'Solution: ' + this.labelOf(this.selected);
        }
    },
    methods: {
        labelOf(key) {
            return SOLUTION_LABELS[key] || key;
        },
        hasText(value) {
            return typeof value === 'string' && value.trim() !== '';
        },
        async load() {
            const id = ++this.requestId;
            this.loading = true;
            this.error = '';
            this.pending = false;
            try {
                const response = await fetch(`/api/assessment/results/${this.resultId}/solutions`, {
                    credentials: 'include'
                });
                if (id !== this.requestId) return;
                if (response.status === 401) {
                    localStorage.removeItem('authenticated');
                    localStorage.removeItem('username');
                    this.$router.push('/login');
                    return;
                }
                const data = await response.json().catch(() => null);
                if (id !== this.requestId) return;
                if (response.ok && data && Array.isArray(data.solutions)) {
                    this.solutions = data.solutions;
                    if (!data.solutions.some(s => s.key === this.selected) && data.solutions.length) {
                        this.selected = data.solutions[0].key;
                    }
                    this.$emit('loaded', data.solutions);
                } else {
                    this.pending = response.status === 409;
                    this.error = (data && data.message) || 'Could not load the solution.';
                }
            } catch (e) {
                if (id !== this.requestId) return;
                this.error = 'Could not reach the server. Please try again.';
            } finally {
                if (id === this.requestId) this.loading = false;
            }
        },
        async copyReference() {
            const text = this.current && this.current.referenceSolution;
            if (!text) return;
            try {
                await navigator.clipboard.writeText(text);
                this.copied = true;
                clearTimeout(this.copiedTimer);
                this.copiedTimer = setTimeout(() => { this.copied = false; }, 2000);
            } catch (e) {
                // Silent: the code stays selectable in the editor.
            }
        },
        close() {
            this.$emit('close');
        },
        onKeydown(event) {
            if (event.key === 'Escape') {
                event.preventDefault();
                this.close();
                return;
            }
            if (event.key !== 'Tab') return;
            const items = Array.from(this.$refs.dialog.querySelectorAll(SOLUTION_FOCUSABLE));
            if (!items.length) return;
            const first = items[0];
            const last = items[items.length - 1];
            if (event.shiftKey && document.activeElement === first) {
                event.preventDefault();
                last.focus();
            } else if (!event.shiftKey && document.activeElement === last) {
                event.preventDefault();
                first.focus();
            }
        }
    },
    mounted() {
        this.opener = document.activeElement;
        if (this.$refs.closeBtn) this.$refs.closeBtn.focus();
        if (!this.solutions) this.load();
    },
    unmounted() {
        this.requestId++;
        clearTimeout(this.copiedTimer);
        if (this.opener && this.opener.focus && document.contains(this.opener)) this.opener.focus();
    }
};
