const RegisterComponent = {
    template: `
        <div class="auth-container">
            <div class="auth-card">
                <div class="auth-header">
                    <h1>Interviewer</h1>
                    <p class="subtitle">Coding Challenge Platform</p>
                </div>

                <form @submit.prevent="handleRegister">
                    <h2>Create Account</h2>

                    <div v-if="registerError" class="alert alert-error">
                        <span class="alert-icon">⚠️</span>
                        {{ registerError }}
                    </div>

                    <div class="form-group">
                        <label for="register-username">Username</label>
                        <input
                            type="text"
                            id="register-username"
                            v-model="username"
                            placeholder="3-50 characters"
                            required
                            autofocus
                            :disabled="registering"
                        >
                    </div>

                    <div class="form-group">
                        <label for="register-password">Password</label>
                        <input
                            type="password"
                            id="register-password"
                            v-model="password"
                            placeholder="At least 6 characters"
                            required
                            :disabled="registering"
                        >
                    </div>

                    <div class="form-group">
                        <label for="register-confirm">Confirm Password</label>
                        <input
                            type="password"
                            id="register-confirm"
                            v-model="confirmPassword"
                            placeholder="Re-enter your password"
                            required
                            :disabled="registering"
                        >
                    </div>

                    <button type="submit" class="btn btn-primary" :disabled="registering">
                        {{ registering ? 'Creating account...' : 'Register' }}
                    </button>

                    <p class="form-footer">
                        Already have an account?
                        <router-link to="/login" class="link">Sign in</router-link>
                    </p>
                </form>
            </div>
        </div>
    `,
    data() {
        return {
            username: '',
            password: '',
            confirmPassword: '',
            registering: false,
            registerError: ''
        };
    },
    methods: {
        async handleRegister() {
            this.registerError = '';

            if (this.password !== this.confirmPassword) {
                this.registerError = 'Passwords do not match';
                return;
            }

            this.registering = true;

            try {
                const response = await fetch('/api/auth/register', {
                    method: 'POST',
                    headers: {
                        'Content-Type': 'application/json',
                    },
                    body: JSON.stringify({
                        username: this.username,
                        password: this.password,
                        confirmPassword: this.confirmPassword
                    })
                });

                const data = await response.json();

                if (data.success) {
                    // Auto-fill login form and redirect
                    this.$router.push({
                        name: 'Login',
                        params: { prefillUsername: data.username }
                    });
                } else {
                    this.registerError = data.message || 'Registration failed';
                }
            } catch (error) {
                this.registerError = 'Error registering. Please try again.';
                console.error('Registration error:', error);
            } finally {
                this.registering = false;
            }
        }
    }
};
