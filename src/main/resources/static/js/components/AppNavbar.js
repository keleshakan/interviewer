const AppNavbar = {
    template: `
        <nav class="navbar">
            <div class="navbar-brand">
                <router-link to="/dashboard" class="brand-link"><h1>Interviewer</h1></router-link>
            </div>
            <div class="navbar-menu">
                <span class="user-info">Welcome, <strong>{{ currentUser }}</strong></span>
                <button @click="handleLogout" class="btn btn-secondary btn-sm">Logout</button>
            </div>
        </nav>
    `,
    data() {
        return {
            currentUser: localStorage.getItem('username') || 'User'
        };
    },
    methods: {
        async handleLogout() {
            try {
                await fetch('/api/auth/logout', { method: 'POST', credentials: 'include' });
            } catch (error) {
                console.error('Logout error:', error);
            }
            localStorage.removeItem('authenticated');
            localStorage.removeItem('username');
            this.$router.push('/login');
        }
    }
};
