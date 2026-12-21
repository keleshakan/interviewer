// The signed-in user's settings (GET/PUT /api/settings), shared by the Settings page, the level selection and the
// assessment page. Not cached: another user may sign in without the page reloading.

/** Resolves to { timedAssessments } or null if the settings can't be loaded. */
function loadUserSettings() {
    return fetch('/api/settings', { credentials: 'include' })
        .then(response => response.ok ? response.json() : null)
        .catch(() => null);
}

/** Saves the settings; resolves to the saved settings, or throws with a message to show. */
async function saveUserSettings(settings) {
    let response;
    try {
        response = await fetch('/api/settings', {
            method: 'PUT',
            headers: { 'Content-Type': 'application/json' },
            credentials: 'include',
            body: JSON.stringify(settings)
        });
    } catch (e) {
        throw new Error('Could not reach the server. Please try again.');
    }
    if (response.status === 401) {
        const error = new Error('Your session has ended. Please sign in again.');
        error.unauthorized = true;
        throw error;
    }
    if (!response.ok) throw new Error('Could not save the setting.');
    const saved = await response.json();
    return saved;
}

const AssessmentSettings = {
    template: `
        <section class="info-section assessment-settings" aria-labelledby="assessment-settings-heading">
            <h3 id="assessment-settings-heading">Assessment</h3>

            <p v-if="loading" class="generation-note"><span class="spinner spinner-sm" aria-hidden="true"></span> Loading...</p>

            <div v-else-if="loadError" class="alert alert-error" role="alert">
                <span>{{ loadError }}</span>
                <button type="button" class="btn btn-secondary btn-sm" @click="load">Retry</button>
            </div>

            <template v-else>
                <label class="settings-toggle">
                    <input type="checkbox" v-model="timedAssessments" :disabled="saving" @change="save"
                           aria-describedby="timed-assessments-help">
                    <span>Timed assessments</span>
                </label>
                <p id="timed-assessments-help" class="generation-note">
                    On: every section has a time limit and ends by itself when the time runs out.
                    Off: no time limits; the time you take is still recorded. Applies to assessments you start after the change.
                </p>
                <p class="sr-only" role="status" aria-live="polite">{{ savedMessage }}</p>
                <p v-if="savedMessage" class="settings-saved" aria-hidden="true">✓ {{ savedMessage }}</p>
                <div v-if="error" class="alert alert-error" role="alert">{{ error }}</div>
            </template>
        </section>
    `,
    data() {
        return {
            loading: true,
            loadError: '',
            saving: false,
            error: '',
            savedMessage: '',
            timedAssessments: true
        };
    },
    created() {
        this.load();
    },
    methods: {
        async load() {
            this.loading = true;
            this.loadError = '';
            const settings = await loadUserSettings();
            if (settings) {
                this.timedAssessments = settings.timedAssessments;
            } else {
                this.loadError = 'Could not load your settings.';
            }
            this.loading = false;
        },
        async save() {
            const wanted = this.timedAssessments;
            this.saving = true;
            this.error = '';
            this.savedMessage = '';
            try {
                const saved = await saveUserSettings({ timedAssessments: wanted });
                this.timedAssessments = saved.timedAssessments;
                this.savedMessage = saved.timedAssessments ? 'Assessments are timed.' : 'Assessments have no time limits.';
            } catch (e) {
                if (e.unauthorized) {
                    localStorage.removeItem('authenticated');
                    localStorage.removeItem('username');
                    this.$router.push('/login');
                    return;
                }
                this.timedAssessments = !wanted;
                this.error = e.message;
            } finally {
                this.saving = false;
            }
        }
    }
};
