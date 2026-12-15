// One indentation level in the code editor.
const EDITOR_INDENT = '    ';
// Characters that open a pair, and the character that closes it.
const EDITOR_PAIRS = { '(': ')', '[': ']', '{': '}', '"': '"', "'": "'" };
const EDITOR_CLOSERS = [')', ']', '}'];
const EDITOR_QUOTES = ['"', "'"];
// Pressing these alone must not disarm "Esc, then Tab" (Shift comes before Shift+Tab).
const EDITOR_MODIFIER_KEYS = ['Shift', 'Control', 'Alt', 'Meta', 'CapsLock', 'AltGraph'];

/**
 * A plain textarea for Java code with line numbers, indentation help and bracket pairs. Use it with v-model.
 * Tab indents, so keyboard users leave the editor with Esc, then Tab (WCAG 2.1.2). Read-only: no key is changed.
 */
const CodeEditor = {
    props: {
        modelValue: { type: String, default: '' },
        readonly: { type: Boolean, default: false },
        id: { type: String, default: null },
        describedby: { type: String, default: null }
    },
    emits: ['update:modelValue'],
    template: `
        <div class="code-editor-box">
            <div class="code-editor-wrap">
                <div ref="gutter" class="code-gutter" aria-hidden="true">{{ lineNumbers }}</div>
                <textarea ref="input" class="code-editor" wrap="off" spellcheck="false" autocomplete="off"
                          autocapitalize="off" :id="id" :aria-describedby="describedby" :readonly="readonly"
                          :value="modelValue" @input="onInput" @keydown="onKeydown" @scroll="syncScroll"
                          @mousedown="escaped = false" @blur="escaped = false"></textarea>
            </div>
            <p class="editor-escape-note" aria-live="polite">{{ escaped ? 'Tab now moves to the next control' : '' }}</p>
        </div>
    `,
    data() {
        return {
            // Esc was pressed: the next Tab or Shift+Tab moves focus instead of indenting.
            escaped: false
        };
    },
    computed: {
        lineNumbers() {
            const count = (this.modelValue || '').split('\n').length;
            return Array.from({ length: count }, (_, i) => i + 1).join('\n');
        }
    },
    methods: {
        onInput(event) {
            this.$emit('update:modelValue', event.target.value);
            this.syncScroll();
        },
        syncScroll() {
            const input = this.$refs.input;
            const gutter = this.$refs.gutter;
            if (input && gutter) gutter.scrollTop = input.scrollTop;
        },
        onKeydown(event) {
            if (this.readonly || event.isComposing) return;
            if (EDITOR_MODIFIER_KEYS.includes(event.key)) return;
            if (event.key === 'Escape') {
                this.escaped = true;
                return;
            }
            if (event.key === 'Tab' && this.escaped) {
                // Let the browser move the focus; the blur disarms the flag.
                return;
            }
            this.escaped = false;
            if (event.ctrlKey || event.altKey || event.metaKey) return;

            const el = this.$refs.input;
            const value = el.value;
            const start = el.selectionStart;
            const end = el.selectionEnd;
            const before = start > 0 ? value[start - 1] : '';
            const after = value[end] || '';

            if (event.key === 'Tab') {
                event.preventDefault();
                if (event.shiftKey) {
                    this.outdentLines(value, start, end);
                } else if (value.slice(start, end).includes('\n')) {
                    this.indentLines(value, start, end);
                } else {
                    this.replace(start, end, EDITOR_INDENT, start + EDITOR_INDENT.length, start + EDITOR_INDENT.length);
                }
            } else if (event.key === 'Enter') {
                event.preventDefault();
                this.newLine(value, start, end);
            } else if (event.key === 'Backspace') {
                if (start === end && before && EDITOR_PAIRS[before] === after) {
                    event.preventDefault();
                    this.replace(start - 1, start + 1, '', start - 1, start - 1);
                }
            } else if (start === end && after === event.key
                && (EDITOR_CLOSERS.includes(event.key) || EDITOR_QUOTES.includes(event.key))) {
                // Typing the closer that is already there only steps over it.
                event.preventDefault();
                el.setSelectionRange(start + 1, start + 1);
            } else if (EDITOR_PAIRS[event.key]) {
                const open = event.key;
                const close = EDITOR_PAIRS[open];
                if (start !== end) {
                    event.preventDefault();
                    this.replace(start, end, open + value.slice(start, end) + close, start + 1, end + 1);
                } else if (EDITOR_QUOTES.includes(open)
                    // A quote pairs unless it follows a letter, digit or backslash ("it's", "\"").
                    ? !/[\p{L}\p{N}\\]/u.test(before)
                    // A bracket pairs unless a letter or digit follows ("(x" stays "(x", not "()x").
                    : !/[\p{L}\p{N}]/u.test(after)) {
                    event.preventDefault();
                    this.replace(start, end, open + close, start + 1, start + 1);
                }
            }
        },
        /** Enter: keep the line's indent; one level more after "{", and "}" right after the caret goes below. */
        newLine(value, start, end) {
            const lineStart = value.lastIndexOf('\n', start - 1) + 1;
            const indent = /^[ \t]*/.exec(value.slice(lineStart, start))[0];
            const opensBlock = value.slice(lineStart, start).trimEnd().endsWith('{');
            if (opensBlock && value[end] === '}') {
                const middle = '\n' + indent + EDITOR_INDENT;
                const caret = start + middle.length;
                this.replace(start, end, middle + '\n' + indent, caret, caret);
            } else {
                const text = '\n' + indent + (opensBlock ? EDITOR_INDENT : '');
                this.replace(start, end, text, start + text.length, start + text.length);
            }
        },
        /**
         * The lines touched by the selection, from the start of the first to the end of the last. A line the
         * selection only reaches at its very start is not included.
         */
        selectedLines(value, start, end) {
            const lineStart = value.lastIndexOf('\n', start - 1) + 1;
            const lastEnd = end > start && value[end - 1] === '\n' ? end - 1 : end;
            let lineEnd = value.indexOf('\n', lastEnd);
            if (lineEnd === -1) lineEnd = value.length;
            const lines = value.slice(lineStart, lineEnd).split('\n');
            const starts = [];
            let offset = lineStart;
            for (const line of lines) {
                starts.push(offset);
                offset += line.length + 1;
            }
            return { lineStart, lineEnd, lines, starts };
        },
        indentLines(value, start, end) {
            const { lineStart, lineEnd, lines, starts } = this.selectedLines(value, start, end);
            const size = EDITOR_INDENT.length;
            // A position moves by one indent for every selected line that starts before it.
            const moved = pos => pos + starts.filter(s => s < pos).length * size;
            const text = lines.map(line => EDITOR_INDENT + line).join('\n');
            this.replace(lineStart, lineEnd, text, start === lineStart ? lineStart : moved(start), moved(end));
        },
        outdentLines(value, start, end) {
            const { lineStart, lineEnd, lines, starts } = this.selectedLines(value, start, end);
            const removed = lines.map(line => /^ {0,4}/.exec(line)[0].length);
            if (removed.every(n => n === 0)) return;
            const moved = pos => pos - starts.reduce((sum, s, i) => s <= pos ? sum + Math.min(removed[i], pos - s) : sum, 0);
            const text = lines.map((line, i) => line.slice(removed[i])).join('\n');
            this.replace(lineStart, lineEnd, text, moved(start), moved(end));
        },
        /**
         * Replaces value[from, to) with text and selects [selStart, selEnd). Uses the browser's own editing, so
         * Ctrl+Z can undo it; where that is missing, the text is set directly (no undo).
         */
        replace(from, to, text, selStart, selEnd) {
            const el = this.$refs.input;
            el.focus();
            el.setSelectionRange(from, to);
            let done = false;
            try {
                done = text === '' ? document.execCommand('delete', false) : document.execCommand('insertText', false, text);
            } catch (e) {
                done = false;
            }
            if (!done) {
                el.setRangeText(text, from, to, 'end');
            }
            el.setSelectionRange(selStart, selEnd);
            this.$emit('update:modelValue', el.value);
            this.syncScroll();
        }
    },
    updated() {
        this.syncScroll();
    }
};
