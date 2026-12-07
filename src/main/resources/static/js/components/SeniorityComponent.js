const SENIORITY_LEVELS = [
    { value: 'junior', label: 'Junior', icon: '🌱', description: '0–2 years of experience. Fundamentals, basic data structures and simple algorithms.' },
    { value: 'mid', label: 'Mid-Level', icon: '🚀', description: '2–5 years of experience. Problem solving, clean code and common design patterns.' },
    { value: 'senior', label: 'Senior', icon: '🏆', description: '5+ years of experience. Complex algorithms, system design and optimization.' }
];

const SeniorityComponent = {
    components: { AppNavbar },
    template: `
        <div class="main-app">
            <app-navbar></app-navbar>

            <main class="content">
                <div class="container">
                    <div class="dashboard-header">
                        <h2>Select Your Seniority</h2>
                        <p class="subtitle-text">The assessment will be tailored to the level you choose</p>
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
                        </div>
                    </div>

                    <div class="page-actions">
                        <button class="btn btn-secondary" @click="$router.push('/dashboard')">Back</button>
                        <button class="btn btn-primary btn-inline" :disabled="!selected" @click="startAssessment">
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
            selected: null
        };
    },
    methods: {
        startAssessment() {
            this.$router.push({ path: '/interview/assessment', query: { level: this.selected } });
        }
    }
};
