const SettingsComponent = {
    components: { AppNavbar, GenerationSettings },
    template: `
        <div class="main-app">
            <app-navbar></app-navbar>

            <main class="content">
                <div class="container">
                    <div class="dashboard-header">
                        <h2>Settings</h2>
                        <p class="subtitle-text">Your account and the question bank</p>
                    </div>

                    <div class="info-section">
                        <h3>Account</h3>
                        <p>Username: <strong>{{ username }}</strong></p>
                    </div>

                    <generation-settings></generation-settings>

                    <div class="page-actions">
                        <button class="btn btn-secondary" @click="$router.push('/dashboard')">Back</button>
                    </div>
                </div>
            </main>
        </div>
    `,
    data() {
        return {
            username: localStorage.getItem('username') || 'User'
        };
    }
};
