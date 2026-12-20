const GENERATION_STATE_LABELS = {
    IDLE: 'Not running',
    RUNNING: 'Running',
    STOPPING: 'Stopping',
    STOPPED: 'Stopped',
    COMPLETED: 'Finished',
    FAILED: 'Failed'
};

const GENERATION_PHASE_LABELS = {
    WAITING_FOR_CANDIDATE: "Waiting for a candidate's assessment to finish",
    BACKING_OFF: 'Retrying in a moment after an error',
    WRITING: 'Writing questions',
    CHECKING: 'Checking',
    REVIEWING: 'Reviewing',
    TESTING: 'Testing',
    SAVING: 'Saving'
};

const GenerationSettings = {
    template: `
        <section class="info-section generation" aria-labelledby="gen-heading">
            <h3 id="gen-heading">Generation</h3>
            <p>Generates multiple-choice and coding questions in the background and saves the ones that pass every check in the question bank. It uses your Claude usage and stops at {{ threshold }}% of the limit, or when you press Stop.</p>

            <div class="sr-only" role="status" aria-live="polite">{{ announcement }}</div>

            <p v-if="loading" class="generation-note"><span class="spinner spinner-sm" aria-hidden="true"></span> Loading...</p>

            <div v-else-if="loadError" class="alert alert-error" role="alert">
                <span>{{ loadError }}</span>
                <button type="button" class="btn btn-secondary btn-sm" @click="reload">Retry</button>
            </div>

            <template v-else>
                <div v-if="error" class="alert alert-error" role="alert">{{ error }}</div>

                <div v-if="noGaugeMessage" class="alert alert-warning" role="alert">
                    <span>{{ noGaugeMessage }}</span>
                    <button type="button" class="btn btn-secondary btn-sm" :disabled="busy" @click="start(true)">Run without a gauge</button>
                </div>

                <form v-if="!isActive" class="generation-form" @submit.prevent="start(false)">
                    <fieldset>
                        <legend>Levels</legend>
                        <label v-for="lv in levelOptions" :key="lv.value" class="generation-check">
                            <input type="checkbox" :value="lv.value" v-model="levels" :disabled="busy">
                            {{ lv.label }}
                        </label>
                    </fieldset>
                    <p v-if="levels.length === 0" class="generation-note">Choose at least one level.</p>

                    <div class="generation-grid">
                        <div class="generation-field">
                            <label for="gen-target-mc">Stop after N multiple-choice questions per level (leave empty to run until stopped)</label>
                            <input id="gen-target-mc" type="number" min="1" max="10000" inputmode="numeric" v-model="targetMc" :disabled="busy">
                        </div>
                        <div class="generation-field">
                            <label for="gen-target-coding">Stop after N coding questions per level (leave empty to run until stopped)</label>
                            <input id="gen-target-coding" type="number" min="1" max="10000" inputmode="numeric" v-model="targetCoding" :disabled="busy">
                        </div>
                    </div>

                    <button type="submit" class="btn btn-primary" :disabled="busy || levels.length === 0">
                        {{ busy ? 'Starting...' : 'Start generating' }}
                    </button>
                </form>

                <div v-else class="generation-actions">
                    <button type="button" ref="stopButton" class="btn btn-danger" :disabled="stopping || status.state === 'STOPPING'" @click="stop">
                        {{ (stopping || status.state === 'STOPPING') ? 'Stopping...' : 'Stop' }}
                    </button>
                </div>

                <div class="generation-status" ref="statusBlock" tabindex="-1">
                    <p>
                        <span class="status-chip" :class="'status-' + status.state.toLowerCase()">{{ stateLabel }}</span>
                        <span v-if="phaseText" class="generation-note">{{ phaseText }}</span>
                    </p>
                    <p v-if="!isActive && status.message">{{ status.message }}</p>
                    <p v-if="resetNote">{{ resetNote }}</p>
                    <template v-if="status.run">
                        <p v-if="status.startedAt">Elapsed: <strong>{{ elapsedText }}</strong></p>
                        <ul class="generation-counters">
                            <li>Saved this run: {{ status.run.mcSaved }} multiple choice, {{ status.run.codingSaved }} coding</li>
                            <li>Rejected by the checks: {{ status.run.mcRejected }} multiple choice, {{ status.run.codingRejected }} coding</li>
                            <li>Duplicates skipped: {{ status.run.duplicates }}</li>
                            <li>Batches: {{ status.run.batches }} ({{ status.run.failedBatches }} failed)</li>
                        </ul>
                    </template>
                    <p v-if="status.lastError" class="generation-last-error">Last error: {{ status.lastError.message }}<span v-if="status.lastError.at"> ({{ timeText(status.lastError.at) }})</span></p>
                </div>

                <div class="generation-usage">
                    <h4 id="gen-usage-heading">Claude usage</h4>
                    <template v-if="usage.source === 'NONE' || !usage.windows || usage.windows.length === 0">
                        <p class="generation-note">No usage figure available yet. It appears after the first batch.</p>
                    </template>
                    <template v-else>
                        <p v-if="usage.source === 'ESTIMATE'" class="generation-note">Estimated from this app's own use; set llm.usage.estimate-budget-usd-5h.</p>
                        <div v-for="w in usage.windows" :key="w.window" class="usage-meter">
                            <div class="usage-meter-bar">
                                <progress max="100" :value="w.usedPercent" :aria-label="w.label">{{ w.usedPercent }}%</progress>
                                <span class="usage-threshold" :style="{ left: threshold + '%' }" aria-hidden="true"></span>
                            </div>
                            <p v-if="w.window === 'estimate'">{{ w.label }}: {{ w.usedPercent }}% <span class="generation-note">(stops at {{ threshold }}%)</span></p>
                            <p v-else>{{ w.usedPercent }}% of the {{ w.label }}<span v-if="w.resetsAt">, resets {{ timeText(w.resetsAt) }}</span> <span class="generation-note">(stops at {{ threshold }}%)</span></p>
                        </div>
                    </template>
                </div>

                <div class="generation-bank">
                    <p v-if="!stats" class="generation-note">Bank totals are not available right now.</p>
                    <p v-else-if="stats.total === 0">The bank is empty. Press Start generating.</p>
                    <template v-else>
                        <table class="stat-table">
                            <caption>Questions in the bank</caption>
                            <thead>
                                <tr><th scope="col">Level</th><th scope="col">Multiple choice</th><th scope="col">Coding</th></tr>
                            </thead>
                            <tbody>
                                <tr v-for="lv in stats.levels" :key="lv.level">
                                    <th scope="row">{{ lv.levelLabel }}</th>
                                    <td>{{ lv.mc }}<span v-if="lv.groups"> ({{ lv.groups.story }}/{{ lv.groups.code }}/{{ lv.groups.concept }})</span></td>
                                    <td>{{ lv.coding }}</td>
                                </tr>
                                <tr>
                                    <th scope="row">Total</th>
                                    <td>{{ stats.totalMc }}</td>
                                    <td>{{ stats.totalCoding }}</td>
                                </tr>
                            </tbody>
                        </table>
                        <p class="generation-note">Multiple choice split: story/code/concept.</p>
                        <details>
                            <summary>By topic and pattern</summary>
                            <div v-for="lv in stats.levels" :key="'d-' + lv.level" class="generation-detail">
                                <table class="stat-table">
                                    <caption>{{ lv.levelLabel }}: topics</caption>
                                    <thead><tr><th scope="col">Topic</th><th scope="col">Questions</th></tr></thead>
                                    <tbody>
                                        <tr v-if="!lv.topics || lv.topics.length === 0"><td colspan="2">None yet</td></tr>
                                        <tr v-for="t in lv.topics" :key="t.topic"><th scope="row">{{ t.topic }}</th><td>{{ t.count }}</td></tr>
                                    </tbody>
                                </table>
                                <table class="stat-table">
                                    <caption>{{ lv.levelLabel }}: coding patterns</caption>
                                    <thead><tr><th scope="col">Pattern</th><th scope="col">Questions</th></tr></thead>
                                    <tbody>
                                        <tr v-if="!lv.patterns || lv.patterns.length === 0"><td colspan="2">None yet</td></tr>
                                        <tr v-for="p in lv.patterns" :key="p.pattern"><th scope="row">{{ p.pattern }}</th><td>{{ p.count }}</td></tr>
                                    </tbody>
                                </table>
                            </div>
                        </details>
                    </template>
                </div>
            </template>
        </section>
    `,
    data() {
        return {
            loading: true,
            loadError: '',
            error: '',
            noGaugeMessage: '',
            status: { state: 'IDLE', usage: null },
            stats: null,
            levels: ['junior', 'mid', 'senior'],
            levelOptions: [
                { value: 'junior', label: 'Junior' },
                { value: 'mid', label: 'Mid' },
                { value: 'senior', label: 'Senior' }
            ],
            targetMc: '',
            targetCoding: '',
            busy: false,
            stopping: false,
            announcement: '',
            serverOffset: 0,
            now: Date.now(),
            statusTimer: null,
            statsTimer: null,
            clockTimer: null,
            statusLoaded: false,
            destroyed: false
        };
    },
    computed: {
        isActive() {
            return this.status.state === 'RUNNING' || this.status.state === 'STOPPING';
        },
        usage() {
            return this.status.usage || { source: 'NONE', windows: [], thresholdPercent: 80 };
        },
        threshold() {
            return this.usage.thresholdPercent || 80;
        },
        stateLabel() {
            return GENERATION_STATE_LABELS[this.status.state] || this.status.state;
        },
        phaseText() {
            if (!this.isActive) return '';
            const c = this.status.current;
            if (this.status.phase === 'WRITING' && c) {
                return 'Writing questions for ' + c.levelLabel + ', ' + this.kindText(c.kind);
            }
            return GENERATION_PHASE_LABELS[this.status.phase] || '';
        },
        elapsedText() {
            const s = this.status;
            if (!s.startedAt) return '0:00';
            const end = this.isActive ? this.now + this.serverOffset : (s.finishedAt || s.serverNow);
            const total = Math.max(0, Math.floor((end - s.startedAt) / 1000));
            const h = Math.floor(total / 3600);
            const m = Math.floor((total % 3600) / 60);
            const sec = total % 60;
            const pad = n => String(n).padStart(2, '0');
            return h > 0 ? h + ':' + pad(m) + ':' + pad(sec) : m + ':' + pad(sec);
        },
        resetNote() {
            const s = this.status;
            if (s.stopReason !== 'USAGE_THRESHOLD' && s.stopReason !== 'USAGE_LIMIT') return '';
            const w = (this.usage.windows || []).find(x => x.window === this.usage.blockingWindow)
                || (this.usage.windows || []).filter(x => x.resetsAt).sort((a, b) => b.usedPercent - a.usedPercent)[0];
            if (!w || !w.resetsAt) return '';
            return 'You can start it again after the reset at ' + this.timeText(w.resetsAt) + '.';
        }
    },
    created() {
        this.onVisibility = () => {
            if (document.hidden) {
                this.clearTimers();
            } else {
                this.refreshStatus();
                this.refreshStats();
            }
        };
        document.addEventListener('visibilitychange', this.onVisibility);
        this.reload();
    },
    beforeUnmount() {
        this.destroyed = true;
        document.removeEventListener('visibilitychange', this.onVisibility);
        this.clearTimers();
        if (this.clockTimer) clearInterval(this.clockTimer);
        this.clockTimer = null;
    },
    methods: {
        kindText(kind) {
            if (kind === 'CODING' || kind === 'CODE_QUESTION') return 'coding';
            if (kind === 'STORY' || kind === 'CODE' || kind === 'CONCEPT') return 'multiple choice (' + kind.toLowerCase() + ')';
            return 'multiple choice';
        },
        timeText(ms) {
            return new Date(ms).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
        },
        clearTimers() {
            if (this.statusTimer) clearTimeout(this.statusTimer);
            if (this.statsTimer) clearTimeout(this.statsTimer);
            this.statusTimer = null;
            this.statsTimer = null;
        },
        handleUnauthorized() {
            localStorage.removeItem('authenticated');
            localStorage.removeItem('username');
            this.$router.push('/login');
        },
        async api(url, options) {
            const response = await fetch(url, Object.assign({ credentials: 'include' }, options || {}));
            if (response.status === 401) {
                this.handleUnauthorized();
                return null;
            }
            let body = null;
            try { body = await response.json(); } catch (e) { /* no body */ }
            return { ok: response.ok, status: response.status, body };
        },
        async reload() {
            this.loading = true;
            this.loadError = '';
            await Promise.all([this.refreshStatus(true), this.refreshStats()]);
            this.loading = false;
        },
        applyStatus(next) {
            const prev = this.status.state;
            this.serverOffset = next.serverNow ? next.serverNow - Date.now() : 0;
            this.now = Date.now();
            this.status = next;
            if (next.state !== 'STOPPING') this.stopping = false;
            if (this.isActive && !this.clockTimer) {
                this.clockTimer = setInterval(() => { this.now = Date.now(); }, 1000);
            } else if (!this.isActive && this.clockTimer) {
                clearInterval(this.clockTimer);
                this.clockTimer = null;
            }
            const firstLoad = !this.statusLoaded;
            this.statusLoaded = true;
            if (prev !== next.state) this.onStateChange(prev, next, firstLoad);
        },
        onStateChange(prev, next, firstLoad) {
            const wasActive = prev === 'RUNNING' || prev === 'STOPPING';
            if (firstLoad) return;
            if (next.state === 'RUNNING' && !wasActive) {
                this.announcement = 'Generation started';
                this.noGaugeMessage = '';
            } else if (wasActive && !this.isActive) {
                const text = next.message ? ' ' + next.message : '';
                const label = next.state === 'FAILED' ? 'failed' : next.state === 'COMPLETED' ? 'finished' : 'stopped';
                this.announcement = 'Generation ' + label + '.' + text;
                this.refreshStats();
                this.$nextTick(() => { if (this.$refs.statusBlock) this.$refs.statusBlock.focus(); });
            } else if (next.state === 'STOPPING') {
                this.announcement = 'Stopping generation';
            }
        },
        async refreshStatus(first) {
            if (this.destroyed) return;
            if (this.statusTimer) clearTimeout(this.statusTimer);
            this.statusTimer = null;
            try {
                const r = await this.api('/api/bank/generation');
                if (!r) return;
                if (r.ok) {
                    this.loadError = '';
                    this.applyStatus(r.body);
                } else if (first) {
                    this.loadError = (r.body && r.body.message) || 'Could not load the generation status.';
                }
            } catch (e) {
                if (first) this.loadError = 'Could not reach the server. Please try again.';
            }
            this.scheduleStatus();
        },
        scheduleStatus() {
            if (this.destroyed || document.hidden || this.loadError) return;
            if (this.statusTimer) clearTimeout(this.statusTimer);
            const delay = this.isActive ? 3000 : 15000;
            this.statusTimer = setTimeout(() => this.refreshStatus(), delay);
        },
        async refreshStats() {
            if (this.destroyed) return;
            if (this.statsTimer) clearTimeout(this.statsTimer);
            this.statsTimer = null;
            try {
                const r = await this.api('/api/bank/stats');
                if (r && r.ok) this.stats = r.body;
            } catch (e) { /* keep the last figures */ }
            if (this.destroyed || document.hidden) return;
            if (this.isActive) {
                this.statsTimer = setTimeout(() => this.refreshStats(), 15000);
            }
        },
        targetValue(text) {
            const s = String(text === null || text === undefined ? '' : text).trim();
            if (s === '') return null;
            return Number(s);
        },
        async start(acknowledge) {
            if (this.busy) return;
            this.error = '';
            if (!acknowledge) this.noGaugeMessage = '';
            const mc = this.targetValue(this.targetMc);
            const coding = this.targetValue(this.targetCoding);
            const bad = v => v !== null && (!Number.isInteger(v) || v < 1 || v > 10000);
            if (this.levels.length === 0) {
                this.error = 'Choose at least one level.';
                return;
            }
            if (bad(mc) || bad(coding)) {
                this.error = 'Targets must be whole numbers from 1 to 10000, or empty.';
                return;
            }
            this.busy = true;
            try {
                const r = await this.api('/api/bank/generation', {
                    method: 'POST',
                    headers: { 'Content-Type': 'application/json' },
                    body: JSON.stringify({
                        levels: this.levelOptions.map(l => l.value).filter(v => this.levels.includes(v)),
                        targetMcPerLevel: mc,
                        targetCodingPerLevel: coding,
                        acknowledgeNoGauge: acknowledge === true
                    })
                });
                if (!r) return;
                if (r.ok) {
                    this.noGaugeMessage = '';
                    this.applyStatus(r.body);
                    this.scheduleStatus();
                    this.$nextTick(() => { if (this.$refs.stopButton) this.$refs.stopButton.focus(); });
                } else if (r.status === 409 && r.body && r.body.code === 'NO_GAUGE') {
                    this.noGaugeMessage = r.body.message;
                } else if (r.status === 409 && r.body && r.body.code === 'ALREADY_RUNNING') {
                    this.error = r.body.message || 'The generator is already running.';
                    this.refreshStatus();
                } else if (r.status === 409 && r.body && r.body.code === 'USAGE_THRESHOLD') {
                    const at = r.body.resetsAt ? ' You can start it again after ' + this.timeText(r.body.resetsAt) + '.' : '';
                    // resetsAt is epoch ms, shown in local time
                    this.error = (r.body.message || 'Claude usage is over the limit.') + at;
                    this.refreshStatus();
                } else {
                    this.error = (r.body && r.body.message) || 'Could not start the generator.';
                }
            } catch (e) {
                this.error = 'Could not reach the server. Please try again.';
            } finally {
                this.busy = false;
            }
        },
        async stop() {
            if (this.stopping) return;
            this.stopping = true;
            this.error = '';
            try {
                const r = await this.api('/api/bank/generation', { method: 'DELETE' });
                if (!r) return;
                if (r.ok) {
                    this.applyStatus(r.body);
                    this.scheduleStatus();
                } else {
                    this.stopping = false;
                    this.error = (r.body && r.body.message) || 'Could not stop the generator.';
                }
            } catch (e) {
                this.stopping = false;
                this.error = 'Could not reach the server. Please try again.';
            }
        }
    }
};
