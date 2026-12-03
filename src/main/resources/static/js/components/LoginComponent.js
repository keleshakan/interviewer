const LoginComponent = {
    template: `
        <div class="auth-container">
            <div class="auth-card">
                <div class="auth-header">
                    <h1>Interviewer</h1>
                    <p class="subtitle">Coding Challenge Platform</p>
                </div>

                <form @submit.prevent="handleLogin">
                    <h2>Sign In</h2>

                    <div v-if="loginError" class="alert alert-error">
                        <span class="alert-icon">⚠️</span>
                        {{ loginError }}
                    </div>
                    <div v-if="successMessage" class="alert alert-success">
                        <span class="alert-icon">✓</span>
                        {{ successMessage }}
                    </div>

                    <div class="form-group">
                        <label for="login-username">Username</label>
                        <input
                            type="text"
                            id="login-username"
                            v-model="username"
                            placeholder="Enter your username"
                            required
                            autofocus
                            :disabled="loggingIn"
                        >
                    </div>

                    <div class="form-group">
                        <label for="login-password">Password</label>
                        <input
                            type="password"
                            id="login-password"
                            v-model="password"
                            placeholder="Enter your password"
                            required
                            :disabled="loggingIn"
                        >
                    </div>

                    <button type="submit" class="btn btn-primary" :disabled="loggingIn">
                        {{ loggingIn ? 'Signing in...' : 'Sign In' }}
                    </button>

                    <p class="form-footer">
                        Don't have an account?
                        <router-link to="/register" class="link">Register here</router-link>
                    </p>
                </form>
            </div>
        </div>
    `,
    data() {
        return {
            username: '',
            password: '',
            loggingIn: false,
            loginError: '',
            successMessage: ''
        };
    },
    methods: {
        async handleLogin() {
            this.loggingIn = true;
            this.loginError = '';

            try {
                const response = await fetch('/api/auth/login', {
                    method: 'POST',
                    headers: {
                        'Content-Type': 'application/json',
                    },
                    credentials: 'include',
                    body: JSON.stringify({
                        username: this.username,
                        password: this.password
                    })
                });

                const data = await response.json();

                if (data.success) {
                    localStorage.setItem('authenticated', 'true');
                    localStorage.setItem('username', data.username);
                    this.$router.push('/dashboard');
                } else {
                    this.loginError = data.message || 'Login failed';
                }
            } catch (error) {
                this.loginError = 'Error logging in. Please try again.';
                console.error('Login error:', error);
            } finally {
                this.loggingIn = false;
            }
        }
    }
};
