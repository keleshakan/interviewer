const DashboardComponent = {
    template: `
        <div class="main-app">
            <nav class="navbar">
                <div class="navbar-brand">
                    <h1>Interviewer</h1>
                </div>
                <div class="navbar-menu">
                    <span class="user-info">Welcome, <strong>{{ currentUser }}</strong></span>
                    <button @click="handleLogout" class="btn btn-secondary btn-sm">Logout</button>
                </div>
            </nav>

            <main class="content">
                <div class="container">
                    <div class="dashboard-header">
                        <h2>Dashboard</h2>
                        <p class="subtitle-text">Welcome to the Interviewer Platform</p>
                    </div>

                    <div class="dashboard-grid">
                        <div class="card-box">
                            <div class="card-icon">📝</div>
                            <h3>Create Problem</h3>
                            <p>Create new coding challenges for candidates</p>
                            <button class="btn btn-primary btn-sm" @click="goToProblems">Get Started</button>
                        </div>

                        <div class="card-box">
                            <div class="card-icon">👥</div>
                            <h3>Manage Candidates</h3>
                            <p>Invite and track candidate performance</p>
                            <button class="btn btn-primary btn-sm" @click="goCandidates">Get Started</button>
                        </div>

                        <div class="card-box">
                            <div class="card-icon">📊</div>
                            <h3>View Results</h3>
                            <p>Analyze candidate submissions and scores</p>
                            <button class="btn btn-primary btn-sm" @click="goResults">Get Started</button>
                        </div>

                        <div class="card-box">
                            <div class="card-icon">⚙️</div>
                            <h3>Settings</h3>
                            <p>Configure your account preferences</p>
                            <button class="btn btn-primary btn-sm" @click="goSettings">Get Started</button>
                        </div>
                    </div>

                    <div class="info-section">
                        <h3>Quick Stats</h3>
                        <div class="stats-grid">
                            <div class="stat-item">
                                <span class="stat-number">0</span>
                                <span class="stat-label">Problems Created</span>
                            </div>
                            <div class="stat-item">
                                <span class="stat-number">0</span>
                                <span class="stat-label">Active Candidates</span>
                            </div>
                            <div class="stat-item">
                                <span class="stat-number">0</span>
                                <span class="stat-label">Submissions</span>
                            </div>
                            <div class="stat-item">
                                <span class="stat-number">0</span>
                                <span class="stat-label">Avg Score</span>
                            </div>
                        </div>
                    </div>
                </div>
            </main>
        </div>
    `,
    data() {
        return {
            currentUser: localStorage.getItem('username') || 'User'
        };
    },
    methods: {
        async handleLogout() {
            try {
                await fetch('/api/auth/logout', {
                    method: 'POST',
                    credentials: 'include'
                });
                localStorage.removeItem('authenticated');
                localStorage.removeItem('username');
                this.$router.push('/login');
            } catch (error) {
                console.error('Logout error:', error);
            }
        },
        goToProblems() {
            console.log('Navigate to problems page');
            // Will implement routing here later
        },
        goCandidates() {
            console.log('Navigate to candidates page');
        },
        goResults() {
            console.log('Navigate to results page');
        },
        goSettings() {
            console.log('Navigate to settings page');
        }
    },
    mounted() {
        // Verify user is still authenticated
        if (!localStorage.getItem('authenticated')) {
            this.$router.push('/login');
        }
    }
};
