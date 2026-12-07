const DashboardComponent = {
    components: { AppNavbar },
    template: `
        <div class="main-app">
            <app-navbar></app-navbar>

            <main class="content">
                <div class="container">
                    <div class="dashboard-header">
                        <h2>Dashboard</h2>
                        <p class="subtitle-text">Welcome to the Interviewer Platform</p>
                    </div>

                    <div class="dashboard-grid">
                        <div class="card-box">
                            <div class="card-icon">🎯</div>
                            <h3>Enter the Interview</h3>
                            <p>Choose your seniority level and start the assessment</p>
                            <button class="btn btn-primary btn-sm" @click="$router.push('/interview/seniority')">Enter the Interview</button>
                        </div>

                        <div class="card-box">
                            <div class="card-icon">⚙️</div>
                            <h3>Settings</h3>
                            <p>View and manage your account</p>
                            <button class="btn btn-primary btn-sm" @click="$router.push('/settings')">Open Settings</button>
                        </div>
                    </div>
                </div>
            </main>
        </div>
    `
};
