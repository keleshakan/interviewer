const AppNavbar = {
    template: `
        <nav class="navbar">
            <div class="navbar-brand">
                <router-link to="/dashboard" class="brand-link"><h1>Interviewer</h1></router-link>
            </div>
            <div class="navbar-menu">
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
        </nav>
    `,
    data() {
        return {
            currentUser: localStorage.getItem('username') || 'User',
            menuOpen: false
        };
    },
    computed: {
        initial() {
            return this.currentUser.charAt(0).toUpperCase();
        }
    },
    methods: {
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
    },
    unmounted() {
        document.removeEventListener('click', this.closeOnOutsideClick);
    }
};
