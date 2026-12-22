/**
 * QuizRunner: one question at a time, check the answer on the server, see the explanation, next, summary.
 *
 * Shared by practice mode and (step 2d) the spaced-repetition review: the page that uses it only decides where the
 * session comes from and which endpoint checks an answer.
 *
 * Props:
 *   session     the start response: { sessionId, questions: [{ number, topic, scenario, code, question, options }] }.
 *               It never holds a correct answer; the server reveals it per question after the answer.
 *   answerUrl   POST endpoint that checks one answer. Body { sessionId, number, answer }; reply
 *               { correct, correctOptionIndex, explanation, ... }.
 *   againLabel  text of the button on the summary that starts a new session (default "Practise again").
 *   backLabel   text of the back button on the summary (default "Back").
 * Events:
 *   done   once, after the last answer: { correct, total, wrongTopics }
 *   again  the "again" button of the summary, or "Start again" after a replaced session
 *   back   the back button of the summary
 *
 * Keyboard: A-D or 1-4 choose an option, Enter checks the answer, and Enter goes on to the next question once it is
 * checked. The shortcuts exist only while this component is on the page. All text uses {{ }}, never v-html.
 */
/** Start of the server's 409 message when the session is gone; other errors keep the session. A repeated answer for an answered question gets the same 200 result again. */
const QUIZ_SESSION_REPLACED = 'This practice session was replaced';
const QUIZ_REVIEW_SESSION_REPLACED = 'This review session was replaced';

const QuizRunner = {
    props: {
        session: { type: Object, required: true },
        answerUrl: { type: String, required: true },
        againLabel: { type: String, default: 'Practise again' },
        backLabel: { type: String, default: 'Back' }
    },
    emits: ['done', 'again', 'back'],
    template: `
        <div class="quiz-runner">
            <section v-if="!finished && current" class="info-section" aria-label="Question">
                <div class="question-header">
                    <h3 ref="heading" tabindex="-1" class="question-count quiz-heading">Question {{ index + 1 }} of {{ total }}</h3>
                    <span class="topic-chip">{{ current.topic }}</span>
                </div>

                <p v-if="current.scenario" class="scenario">{{ current.scenario }}</p>
                <pre v-if="current.code" class="code-snippet"><code>{{ current.code }}</code></pre>

                <fieldset class="quiz-options" :aria-describedby="result ? 'quiz-result' : null">
                    <legend class="question-text">{{ current.question }}</legend>
                    <label v-for="(option, oi) in current.options" :key="oi" class="option"
                           :class="optionClass(oi)">
                        <input type="radio" name="quiz-option" :value="oi" v-model="selected"
                               :disabled="!!result || checking">
                        <span class="option-letter">{{ letters[oi] }}</span>
                        <span class="option-text">{{ option }}</span>
                        <span v-if="optionMark(oi)" class="quiz-mark">
                            <span aria-hidden="true">{{ optionMark(oi).icon }}</span> {{ optionMark(oi).text }}
                        </span>
                    </label>
                </fieldset>

                <div v-if="error" class="alert alert-error" role="alert">
                    <span class="alert-icon">⚠️</span>{{ error }}
                    <button v-if="replaced" type="button" class="btn btn-secondary btn-sm quiz-inline-btn"
                            @click="$emit('again')">Start again</button>
                </div>

                <div id="quiz-result" class="quiz-live" role="status" aria-live="polite" aria-atomic="true">
                    <div v-if="result" class="feedback" :class="result.correct ? 'feedback-correct' : 'feedback-wrong'">
                        <h4 class="quiz-result-heading">
                            <span aria-hidden="true">{{ result.correct ? '✓' : '✗' }}</span>
                            {{ result.correct ? 'Correct' : 'Incorrect' }}<template v-if="!result.correct">. The correct answer is {{ letters[result.correctOptionIndex] }}.</template>
                        </h4>
                        <p v-if="result.explanation" class="prewrap">{{ result.explanation }}</p>
                        <p v-if="boxLine" class="review-note">{{ boxLine }}</p>
                    </div>
                </div>

                <div class="page-footer">
                    <span class="footer-hint">Keys: A–D or 1–4 choose, Enter {{ result ? 'goes on' : 'checks the answer' }}.</span>
                    <button v-if="!result" type="button" class="btn btn-primary btn-inline"
                            :disabled="selected === null || checking" @click="check">
                        {{ checking ? 'Checking…' : 'Check answer' }}
                    </button>
                    <button v-else ref="nextButton" type="button" class="btn btn-primary btn-inline" @click="next">
                        {{ isLast ? 'Finish' : 'Next question' }}
                    </button>
                </div>
            </section>

            <section v-else-if="finished" class="info-section quiz-summary" aria-label="Summary">
                <h3 ref="summaryHeading" tabindex="-1">Session complete</h3>
                <p class="quiz-score" role="status">You answered <strong>{{ correctCount }} of {{ total }}</strong> correctly.</p>
                <div v-if="wrongTopics.length">
                    <p>Topics to look at again:</p>
                    <ul class="quiz-missed">
                        <li v-for="t in wrongTopics" :key="t">{{ t }}</li>
                    </ul>
                </div>
                <p v-else>No mistakes. Well done.</p>
                <div class="page-actions">
                    <button type="button" class="btn btn-secondary" @click="$emit('back')">{{ backLabel }}</button>
                    <button type="button" class="btn btn-primary btn-inline" @click="$emit('again')">{{ againLabel }}</button>
                </div>
            </section>
        </div>
    `,
    data() {
        return {
            letters: OPTION_LETTERS,
            index: 0,
            selected: null,
            result: null,
            checking: false,
            error: '',
            replaced: false,
            outcomes: [], // { topic, correct } per answered question
            finished: false,
            destroyed: false
        };
    },
    computed: {
        /** Review backend only: where the question moved to. Empty when the answer carries no box. */
        boxLine() {
            const r = this.result;
            if (!r || r.box === null || r.box === undefined) return '';
            if (!r.nextDueAt) return `Moved to box ${r.box}.`;
            const date = typeof formatResultDate === 'function'
                ? formatResultDate(r.nextDueAt)
                : new Date(r.nextDueAt).toLocaleDateString();
            return date ? `Moved to box ${r.box}. Next review: ${date}.` : `Moved to box ${r.box}.`;
        },
        questions() {
            return this.session.questions || [];
        },
        total() {
            return this.questions.length;
        },
        current() {
            return this.questions[this.index] || null;
        },
        isLast() {
            return this.index >= this.total - 1;
        },
        correctCount() {
            return this.outcomes.filter(o => o.correct).length;
        },
        wrongTopics() {
            const topics = [];
            this.outcomes.forEach(o => {
                if (!o.correct && o.topic && !topics.includes(o.topic)) topics.push(o.topic);
            });
            return topics;
        }
    },
    methods: {
        optionClass(oi) {
            if (!this.result) return { selected: this.selected === oi };
            return {
                'option-correct': oi === this.result.correctOptionIndex,
                'option-wrong': oi === this.selected && !this.result.correct,
                selected: oi === this.selected
            };
        },
        /** The text label (never colour only) of an option once the answer is checked. */
        optionMark(oi) {
            if (!this.result) return null;
            if (oi === this.result.correctOptionIndex) {
                return oi === this.selected
                    ? { icon: '✓', text: 'Your answer, correct' }
                    : { icon: '✓', text: 'Correct answer' };
            }
            if (oi === this.selected) return { icon: '✗', text: 'Your answer' };
            return null;
        },
        async check() {
            if (this.checking || this.result || this.selected === null || !this.current) return;
            this.checking = true;
            this.error = '';
            this.replaced = false;
            try {
                const response = await fetch(this.answerUrl, {
                    method: 'POST',
                    credentials: 'include',
                    headers: { 'Content-Type': 'application/json' },
                    body: JSON.stringify({
                        sessionId: this.session.sessionId,
                        number: this.current.number,
                        answer: this.selected
                    })
                });
                if (this.destroyed) return;
                if (response.status === 401) {
                    localStorage.removeItem('authenticated');
                    localStorage.removeItem('username');
                    this.$router.push('/login');
                    return;
                }
                if (!response.ok) {
                    let message = '';
                    try {
                        message = (await response.json()).message || '';
                    } catch (e) {
                        // No JSON body: use the plain text below.
                    }
                    this.replaced = response.status === 409 && (message.startsWith(QUIZ_SESSION_REPLACED) || message.startsWith(QUIZ_REVIEW_SESSION_REPLACED));
                    this.error = message || 'Could not check your answer.';
                    return;
                }
                const body = await response.json();
                if (this.destroyed) return;
                this.result = body;
                this.outcomes.push({ topic: this.current.topic, correct: !!body.correct });
                this.$nextTick(() => {
                    // The live region announces the result; focus goes to the Next/Finish button, not into the region.
                    if (this.$refs.nextButton) this.$refs.nextButton.focus();
                });
            } catch (e) {
                console.error('Quiz answer error:', e);
                if (!this.destroyed) this.error = 'Could not reach the server. Please try again.';
            } finally {
                if (!this.destroyed) this.checking = false;
            }
        },
        next() {
            if (!this.result) return;
            if (this.isLast) {
                this.finished = true;
                this.$emit('done', {
                    correct: this.correctCount,
                    total: this.total,
                    wrongTopics: this.wrongTopics.slice()
                });
                this.$nextTick(() => {
                    if (this.$refs.summaryHeading) this.$refs.summaryHeading.focus();
                });
                return;
            }
            this.index++;
            this.selected = null;
            this.result = null;
            this.error = '';
            this.replaced = false;
            this.$nextTick(() => {
                if (this.$refs.heading) this.$refs.heading.focus();
            });
        },
        /** A-D or 1-4 choose an option, Enter checks the answer or goes on. Off while typing and with Ctrl, Alt or Meta. */
        onShortcut(event) {
            if (this.finished || !this.current || this.checking) return;
            if (!event.key || event.ctrlKey || event.altKey || event.metaKey || event.defaultPrevented) return;
            const target = event.target;
            if (isTextTarget(target)) return;
            if (event.key === 'Enter') {
                // A focused button or link handles Enter itself.
                if (event.repeat || (target.closest && target.closest('button, a, summary'))) return;
                event.preventDefault();
                if (this.result) this.next();
                else this.check();
                return;
            }
            if (this.result || event.key.length !== 1) return;
            // Choice keys belong to the quiz only: not on buttons, links, form fields or in the navbar/header.
            if (target.closest) {
                if (target.closest('button, a, select, textarea, summary, nav, header, [role="button"], [role="link"]')) return;
                const field = target.closest('input');
                if (field && !(field.type === 'radio' && field.name === 'quiz-option')) return;
            }
            const key = event.key.toLowerCase();
            const index = OPTION_KEYS.map(keys => keys.indexOf(key)).find(i => i !== -1);
            if (index === undefined || index >= this.current.options.length) return;
            event.preventDefault();
            this.selected = index;
        }
    },
    mounted() {
        document.addEventListener('keydown', this.onShortcut);
        this.$nextTick(() => {
            if (this.$refs.heading) this.$refs.heading.focus();
        });
    },
    unmounted() {
        this.destroyed = true;
        document.removeEventListener('keydown', this.onShortcut);
    }
};
