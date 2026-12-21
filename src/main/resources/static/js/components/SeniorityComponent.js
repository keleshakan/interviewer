const SENIORITY_LEVELS = [
    { value: 'junior', label: 'Junior', icon: '🌱', description: '0–2 years of experience. Fundamentals, basic data structures and simple algorithms.' },
    { value: 'mid', label: 'Mid-Level', icon: '🚀', description: '2–5 years of experience. Problem solving, clean code and REST APIs.' },
    { value: 'senior', label: 'Senior', icon: '🏆', description: '5+ years of experience. Complex algorithms, system design and optimization.' }
];

// The time limits of every level come from the server: they depend on its assessment.time-scale setting.
let timeLimitsRequest = null;

/** Resolves to { junior: { multipleChoice, codeReview, design }, ... } in seconds, or null if they can't be loaded. */
function loadTimeLimits() {
    if (!timeLimitsRequest) {
        timeLimitsRequest = fetch('/api/assessment/time-limits', { credentials: 'include' })
            .then(response => response.ok ? response.json() : null)
            .catch(() => null)
            .then(limits => {
                if (!limits) timeLimitsRequest = null; // try again next time
                return limits;
            });
    }
    return timeLimitsRequest;
}

/** A level's limits in whole minutes, plus their total; null while unknown. */
function limitMinutes(limits, level) {
    const seconds = limits && limits[level];
    if (!seconds) return null;
    const mc = Math.round(seconds.multipleChoice / 60);
    const review = Math.round(seconds.codeReview / 60);
    const design = Math.round(seconds.design / 60);
    return { mc, review, design, total: mc + review + design };
}

const SeniorityComponent = {
    components: { AppNavbar },
    template: `
        <div class="main-app">
            <app-navbar></app-navbar>

            <main class="content">
                <div class="container">
                    <div class="dashboard-header">
                        <h2>Select Your Seniority</h2>
                        <p class="subtitle-text">The assessment will be tailored to the level you choose. {{ untimed ? 'Time limits are off (see Settings)' : 'Each part is timed separately' }}, and you can't go back to a part once you've moved on.</p>
                    </div>

                    <fieldset class="level-group dashboard-grid">
                        <legend class="sr-only">Seniority level</legend>
                        <label
                            v-for="level in levels"
                            :key="level.value"
                            class="card-box selectable"
                            :class="{ selected: selected === level.value }"
                        >
                            <input type="radio" class="sr-only level-radio" name="level" :value="level.value" v-model="selected"
                                   :aria-label="level.label"
                                   :aria-describedby="'level-desc-' + level.value + (untimed || minutes(level.value) ? ' level-time-' + level.value : '')">
                            <div class="card-icon" aria-hidden="true">{{ level.icon }}</div>
                            <h3>{{ level.label }}</h3>
                            <p :id="'level-desc-' + level.value">{{ level.description }}</p>
                            <p v-if="untimed" :id="'level-time-' + level.value" class="level-time">⏱ No time limit</p>
                            <p v-else-if="minutes(level.value)" :id="'level-time-' + level.value" class="level-time">
                                ⏱ {{ minutes(level.value).total }} min:
                                {{ minutes(level.value).mc }} multiple choice, {{ minutes(level.value).review }} code review, {{ minutes(level.value).design }} design
                            </p>
                        </label>
                    </fieldset>

                    <div class="info-section rules">
                        <h3>Before you start</h3>
                        <ul class="rules-list">
                            <li v-if="leaveDetectionEnabled"><strong>Stay on this tab.</strong> While a part is running, the app detects when you
                                switch to another tab, window or application. The first time, you'll see a warning when
                                you come back. <strong>The second time, the assessment is submitted and finished at
                                once</strong> with the answers you have given so far.</li>
                            <li v-if="!untimed"><strong>The clock keeps running</strong> while you are away. Time spent elsewhere is not
                                given back.</li>
                            <li><strong>Work on your own.</strong> Don't use other websites, AI assistants or an IDE
                                during the assessment.</li>
                            <li><strong>Don't reload or close the page.</strong> Your answers would be lost.</li>
                        </ul>
                        <label class="rules-accept">
                            <input type="checkbox" v-model="accepted">
                            I have read the rules and will follow them until I submit.
                        </label>
                    </div>

                    <div class="page-actions">
                        <button class="btn btn-secondary" @click="$router.push('/dashboard')">Back</button>
                        <button class="btn btn-primary btn-inline" :disabled="!selected || !accepted" @click="startAssessment">
                            Start Assessment
                        </button>
                    </div>
                </div>
            </main>
        </div>
    `,
    data() {
        return {
            levels: SENIORITY_LEVELS,
            selected: null,
            accepted: false,
            // Leave detection is switched in AssessmentComponent.js (LEAVE_DETECTION_ENABLED, a global defined there,
            // read here at run time). While it is off, the leave rule is not announced.
            leaveDetectionEnabled: typeof LEAVE_DETECTION_ENABLED !== 'undefined' && LEAVE_DETECTION_ENABLED,
            timeLimits: null,
            // The user turned time limits off in Settings.
            untimed: false
        };
    },
    async created() {
        const [limits, settings] = await Promise.all([loadTimeLimits(), loadUserSettings()]);
        this.timeLimits = limits;
        this.untimed = !!settings && settings.timedAssessments === false;
    },
    methods: {
        minutes(level) {
            return limitMinutes(this.timeLimits, level);
        },
        startAssessment() {
            this.$router.push({ path: '/interview/assessment', query: { level: this.selected } });
        }
    }
};
