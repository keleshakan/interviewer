const SENIORITY_LEVELS = [
    { value: 'junior', label: 'Junior', icon: '🌱', description: '0–2 years of experience. Fundamentals, basic data structures and simple algorithms.' },
    { value: 'mid', label: 'Mid-Level', icon: '🚀', description: '2–5 years of experience. Problem solving, clean code and REST APIs.' },
    { value: 'senior', label: 'Senior', icon: '🏆', description: '5+ years of experience. Complex algorithms, system design and optimization.' }
];

// The time limits of every level come from the server: they depend on its assessment.time-scale setting.
let timeLimitsRequest = null;

/** Resolves to { junior: { multipleChoice, coding, classic }, ... } in seconds, or null if they can't be loaded. */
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
    const coding = Math.round(seconds.coding / 60);
    const classic = Math.round(seconds.classic / 60);
    return { mc, coding, classic, total: mc + coding + classic };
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
                        <p class="subtitle-text">The assessment will be tailored to the level you choose. Each part is timed separately, and you can't go back to a part once you've moved on.</p>
                    </div>

                    <div class="dashboard-grid">
                        <div
                            v-for="level in levels"
                            :key="level.value"
                            class="card-box selectable"
                            :class="{ selected: selected === level.value }"
                            @click="selected = level.value"
                        >
                            <div class="card-icon">{{ level.icon }}</div>
                            <h3>{{ level.label }}</h3>
                            <p>{{ level.description }}</p>
                            <p v-if="minutes(level.value)" class="level-time">
                                ⏱ {{ minutes(level.value).total }} min:
                                {{ minutes(level.value).mc }} multiple choice, {{ minutes(level.value).coding }} coding,
                                {{ minutes(level.value).classic }} classic
                            </p>
                        </div>
                    </div>

                    <div class="info-section rules">
                        <h3>Before you start</h3>
                        <ul class="rules-list">
                            <li><strong>Stay on this tab.</strong> While a part is running, the app detects when you
                                switch to another tab, window or application. You'll see a warning when you come back,
                                and every time you leave is counted.</li>
                            <li><strong>The clock keeps running</strong> while you are away. Time spent elsewhere is not
                                given back.</li>
                            <li><strong>Work on your own.</strong> Don't use other websites, AI assistants or an IDE
                                during the assessment.</li>
                            <li><strong>Don't reload or close the page.</strong> Your answers would be lost.</li>
                        </ul>
                        <label class="rules-accept">
                            <input type="checkbox" v-model="accepted">
                            I have read the rules and will stay on this tab until I submit.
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
            timeLimits: null
        };
    },
    async created() {
        this.timeLimits = await loadTimeLimits();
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
