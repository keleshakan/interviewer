const AppNavbar = {
    template: `
        <header class="navbar">
            <div class="navbar-brand">
                <router-link to="/dashboard" class="brand-link"><h1>Interviewer</h1></router-link>
            </div>
            <div class="navbar-menu">
                <nav class="navbar-links" aria-label="Main">
                    <router-link to="/dashboard" class="navbar-link">Dashboard</router-link>
                    <router-link to="/practice" class="navbar-link">Practice</router-link>
                    <router-link to="/review" class="navbar-link" :aria-label="reviewLabel">Review<span v-if="dueCount > 0" aria-hidden="true"> ({{ dueCount }})</span></router-link>
                    <router-link to="/results" class="navbar-link">Results</router-link>
                    <router-link to="/progress" class="navbar-link">Progress</router-link>
                    <router-link to="/learn" class="navbar-link">Learn</router-link>
                </nav>
                <div ref="userMenu" class="user-menu" @keydown.esc="closeMenu(true)">
                    <button ref="toggle" type="button" class="user-menu-toggle" aria-haspopup="menu"
                            :aria-expanded="menuOpen ? 'true' : 'false'" @click="menuOpen = !menuOpen">
                        <span class="user-avatar" aria-hidden="true">{{ initial }}</span>
                        <span class="user-name">{{ currentUser }}</span>
                        <span class="user-caret" :class="{ open: menuOpen }" aria-hidden="true">▾</span>
                    </button>
                    <div v-if="menuOpen" class="user-dropdown" role="menu">
                        <div class="user-dropdown-header">Signed in as <strong>{{ currentUser }}</strong></div>
                        <button type="button" class="user-dropdown-item" role="menuitem" @click="openSettings">
                            <span aria-hidden="true">⚙️</span> Settings
                        </button>
                        <button type="button" class="user-dropdown-item user-dropdown-logout" role="menuitem"
                                @click="handleLogout">
                            <span aria-hidden="true">↪</span> Logout
                        </button>
                    </div>
                </div>
            </div>
        </header>
    `,
    data() {
        return {
            currentUser: localStorage.getItem('username') || 'User',
            menuOpen: false,
            dueCount: 0,
            destroyed: false
        };
    },
    computed: {
        initial() {
            return this.currentUser.charAt(0).toUpperCase();
        },
        reviewLabel() {
            return this.dueCount > 0 ? `Review, ${this.dueCount} due` : 'Review';
        }
    },
    methods: {
        /** The number of review questions that are due. Any failure leaves the link without a number. */
        async loadDueCount() {
            try {
                const response = await fetch('/api/review/summary', { credentials: 'include' });
                if (!response.ok || this.destroyed) return;
                const body = await response.json();
                if (!this.destroyed && body && Number.isFinite(body.dueCount)) this.dueCount = body.dueCount;
            } catch (e) {
                // Silent: the number is only a hint.
            }
        },
        /** @param refocus put the focus back on the name button (after Escape) */
        closeMenu(refocus) {
            if (!this.menuOpen) return;
            this.menuOpen = false;
            if (refocus === true) this.$refs.toggle.focus();
        },
        closeOnOutsideClick(event) {
            if (this.$refs.userMenu && !this.$refs.userMenu.contains(event.target)) this.closeMenu();
        },
        openSettings() {
            this.closeMenu();
            this.$router.push('/settings');
        },
        async handleLogout() {
            this.closeMenu();
            try {
                await fetch('/api/auth/logout', { method: 'POST', credentials: 'include' });
            } catch (error) {
                console.error('Logout error:', error);
            }
            localStorage.removeItem('authenticated');
            localStorage.removeItem('username');
            this.$router.push('/login');
        }
    },
    mounted() {
        document.addEventListener('click', this.closeOnOutsideClick);
        window.addEventListener('review-updated', this.loadDueCount);
        this.loadDueCount();
    },
    unmounted() {
        this.destroyed = true;
        document.removeEventListener('click', this.closeOnOutsideClick);
        window.removeEventListener('review-updated', this.loadDueCount);
    }
};
