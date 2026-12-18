# Interviewer: plan for features A-G (2026-12-15)

> Note: LM Studio was replaced by Claude on 2026-12-18 (today through the Claude Code CLI, no API key); see `docs/ARCHITECTURE.md`.

Author: manager-subagent. Based on the working tree of 2026-12-15 (`master`, last commit `8d98eb5`, one uncommitted
change in `AssessmentComponent.js`: three lines removed from the "Generating" box. **Keep that change**; nobody
reverts it).

Test command for every phase: `./gradlew.bat test --tests "interviewer.inw.*" processResources -q`.
Nobody starts the app or a server. Frontend work is checked by reading the code and by the user in the browser.

## 0. Facts checked before planning

- **Docker is not installed** on this machine: `docker` is not on PATH (Git Bash and `where docker` in cmd), and
  `C:\Program Files\Docker` does not exist. The Docker runner (phase 1) is therefore built and unit-tested on its
  command line only; its real-run test is skipped when Docker is missing. The flag stays OFF.
- `InterviewerApplicationTests` (correct package now) starts the full context on in-memory H2. Every new background
  thread (pre-generation, phase 7) must be switchable off by a property, and that test must switch it off.
- `QuestionReviewer.review` and `AssessmentGenerator.rewrite` catch `RuntimeException`. Phase 4 adds a cancellation
  exception that must pass through those catches.
- `GeneratedAssessment.MultipleChoiceQuestion` does not keep the question's kind or group, and `CodingQuestion` does
  not keep its algorithm pattern. Phases 5 and 6 add them (server-side only).
- `CodingPatterns` holds long descriptions ("a single pass over an array with a running value"). They are prompt
  text, not labels. Phase 5 gives each pattern a short, stable name.
- The SENIOR multiple-choice prompt is about 7.7k characters. **No phase adds text to the multiple-choice or coding
  prompts.** Only phase 3 adds short problem lines (max 200 chars each) to the rewrite prompt, which already carries
  up to 4 problems for at most 4 questions and is much shorter than the first prompt.

## 1. Phases at a glance

| Phase | Feature | Backend | Frontend | Depends on |
|---|---|---|---|---|
| 1 | E. Code runner safety | yes | no | none |
| 2 | C + G. Code editor and keyboard accessibility | no | yes | none (can be built in parallel with phase 1: no shared files) |
| 3 | B. Verify code-snippet answers by running them | yes | no | 1 (`SourceGuard`, JVM flags) |
| 4 | A. Background generation with progress | yes, first | yes, after the contract is merged | 2 (same component file), 3 (stage "checking") |
| 5 | F. Coding progress on the dashboard | yes, first | yes | 4 (touches `AssessmentController.finish`) |
| 6 | D1. Question bank: store checked questions | yes | no | 3, 4, 5 (needs `checked` flag, job service, pattern) |
| 7 | D2. Bank-built and pre-generated assessments | yes, first | small | 6 |

Each phase ends with: tests green, review by manager-subagent against this plan, then manager-subagent applies the
phase's ARCHITECTURE.md entries (listed per phase; they are written in advance here but recorded in the doc only once
the code has landed, so the doc never describes code that does not exist). README lines are added by the subagent
named in the phase.

File ownership rule: backend-subagent owns `src/main/java/**`, `src/test/**`, `src/main/resources/*.yaml`,
`src/main/resources/judge/**` and `README.md`; frontend-subagent owns `src/main/resources/static/**`. In a
frontend-only phase frontend-subagent edits `README.md`.

---

## Phase 1: E. Code runner safety (backend only)

### Decision
Three cheap layers, always on, plus an optional container:
1. **`SourceGuard`**: a static check of *untrusted* source (candidate code, the model's reference solution and
   harness, code snippets in phase 3) before it is compiled. It is applied by the callers on the untrusted parts, not
   inside `CodeRunner.execute`, because the server's own `Judge` helper legitimately uses `java.lang.reflect.Array`.
   Defence in depth only: a determined attacker can still find gaps, which is why the container exists.
2. **Stricter child JVM flags** in the local runner.
3. **`DockerSandbox`** behind `code-runner.docker.enabled` (default `false`): compile stays local (in-process javac,
   `-proc:none`), each run happens in a throw-away container. If the flag is on but Docker does not answer, log one
   WARN and use the local runner.

Rejected: Java `SecurityManager` (deprecated for removal, disabled for good in JDK 24); compiling inside the
container (slower, and in-process javac with `-proc:none` runs no candidate code); one long-lived container shared by
all runs (state leaks between candidates).

### Backend tasks (backend-subagent)

**1. New `src/main/java/interviewer/inw/grading/SourceGuard.java`** (public final class, static methods).
- `public static Optional<String> violation(String source)`: empty when allowed, else a short user-safe reason such
  as `"it uses java.net (network access)"`.
- Before matching: translate `\uXXXX` escapes the way javac does (so `\u0052untime` cannot hide `Runtime`), then
  remove comments, string literals, text blocks and char literals with a small scanner (so a comment mentioning
  `File` is fine). Match identifiers with word boundaries.
- Blocked (reason per group): `ProcessBuilder`, `Runtime.getRuntime`, `ProcessHandle`, `.exec(` (processes);
  `System.exit`, `Runtime.halt`, `.halt(` (stopping the JVM); `java.net`, `Socket`, `URL`, `HttpClient` (network);
  `java.nio.file`, `java.nio.channels`, `Files.`, `Paths.`, `Path.of`, `File`, `FileInputStream`, `FileOutputStream`,
  `FileReader`, `FileWriter`, `RandomAccessFile`, `FileDescriptor` (files); `java.lang.reflect`, `Class.forName`,
  `getDeclaredMethod`, `getDeclaredField`, `getDeclaredConstructor`, `setAccessible`, `java.lang.invoke`,
  `MethodHandles`, `ClassLoader`, `defineClass`, `Unsafe`, `sun.`, `jdk.internal`, `javax.script`, `ScriptEngine`,
  `javax.tools`, `ToolProvider`, `java.lang.instrument` (reflection and code loading); `System.getenv`,
  `System.setProperty`, `System.load`, `System.loadLibrary`, `System.setIn`, `System.setOut`, `System.setErr`,
  `Thread.setDefaultUncaughtExceptionHandler`, `Runtime.addShutdownHook`, `addShutdownHook` (JVM state).
- Not blocked: `java.util.*`, `java.io.BufferedReader`/`InputStreamReader`/`PrintWriter`, `System.in`,
  `System.out`, threads, `Math`, records, streams.

**2. `src/main/java/interviewer/inw/grading/CodeRunner.java`**
- Extract how a run is started into a package-private interface `Sandbox` (new file
  `grading/Sandbox.java`): `List<String> command(Path dir, String mainClass)` and `void cleanUp(String runId)`
  (kill leftovers after a timeout). Implementations: `LocalSandbox` (new file) and `DockerSandbox` (new file).
- `LocalSandbox` command: `java -Xmx128m -Xss4m -XX:MaxMetaspaceSize=64m -XX:ActiveProcessorCount=1
  -XX:TieredStopAtLevel=1 -XX:+UseSerialGC -XX:-UsePerfData -XX:+ExitOnOutOfMemoryError -Djava.io.tmpdir=<dir>
  -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -Duser.language=en -Duser.country=US
  -cp <dir> <mainClass>`. (`-Xss4m`: same recursion depth on every machine, enough for DFS on 10^4 nodes;
  `TieredStopAtLevel=1`: faster start for short runs; reference and candidate get the same flags, so expected
  outputs stay valid.)
- Compile with `--release 21` added to the javac options (the container's JRE is 21; also matches the project).
- Keep the empty environment, output cap, timeout, `MAX_CONCURRENT = 2`, the kill of descendants.
- Constructors: keep `public CodeRunner()` (local, used by tests) and `CodeRunner(Duration, int)`. Add the Spring
  constructor (annotate it `@Autowired`) taking `@Value("${code-runner.docker.enabled:false}") boolean docker`,
  `@Value("${code-runner.docker.image:eclipse-temurin:21-jre}") String image`,
  `@Value("${code-runner.docker.memory:256m}") String memory`, `@Value("${code-runner.docker.pids-limit:64}") int pids`,
  `@Value("${code-runner.docker.timeout:10s}") Duration dockerTimeout`.
- Docker availability: `docker version --format {{.Server.Version}}` (checks the daemon, not only the CLI) with a
  5 s timeout, at first use, cached for 5 minutes. Unavailable -> one WARN per state change, local runner used.
- Public `String sandboxName()` ("local" or "docker"), logged once at startup.

**3. `DockerSandbox` command** (one container per input, unique name per run):
`docker run --rm -i --name interviewer-run-<uuid> --network none --read-only --pids-limit <pids>
--memory <memory> --memory-swap <memory> --cpus 1 --cap-drop ALL --security-opt no-new-privileges
--user 65534:65534 --tmpfs /tmp:rw,noexec,size=16m -v <dir>:/code:ro -w /code <image> java <same JVM flags as
local, with -Djava.io.tmpdir=/tmp> -cp /code <mainClass>`.
On timeout, killing the `docker` CLI process does not stop the container: `cleanUp` must run
`docker kill interviewer-run-<uuid>` (ignore errors). Use the docker timeout instead of the 4 s timeout (container
start adds about a second); document that tests then have more wall time.

**4. Callers**
- `grading/GradingService.runTests`: check the candidate code first. On a violation, do not run it: return
  `TestOutcome(0, total, "Your code uses a blocked API (" + reason + "), so the tests were not run.", null)`. The
  code review still runs, as with a compile error.
- `assessment/AssessmentGenerator.runReference`: check reference and harness; on a violation log WARN and return
  `List.of()` (AI-review-only, like a reference that does not compile).

**5. `src/main/resources/application.yaml`**: add, commented:
```yaml
code-runner:
  docker:
    # Run candidate code in a throw-away container (no network, read-only, memory and process limits).
    # Needs Docker; without it the local runner is used.
    enabled: false
    image: eclipse-temurin:21-jre
    memory: 256m
    pids-limit: 64
    timeout: 10s
```

### Tests
- New `src/test/java/interviewer/inw/grading/SourceGuardTest.java`: each group blocked; `\u0052untime` blocked;
  `File` in a comment or string allowed; a normal LeetCode solution (HashMap, recursion, StringBuilder, streams)
  allowed; the `Judge` source is NOT checked by callers (document by a test that `JudgeProgram.assemble` output is
  still runnable through `CodeRunner`).
- `CodeRunnerTest`: `LocalSandbox.command(...)` contains every flag above; recursion of depth 50_000 in a simple
  method runs OK (proves `-Xss4m`); allocation of 1 GB ends as `RUNTIME_ERROR`, not a hang.
- New `DockerSandboxTest`: command list contains `--network none`, `--read-only`, `--pids-limit`, `--memory`,
  `--user`, `:/code:ro`, a unique `--name`; `cleanUp` builds `docker kill <name>`. A real run test annotated so it is
  skipped when `docker version` fails.
- `CodeRunnerTest`: docker enabled + probe reports unavailable (inject a fake probe through a package-private
  constructor) -> local sandbox used.
- `GradingServiceTest`: candidate code with `Runtime.getRuntime().exec` -> 0 of N tests, summary mentions the blocked
  API, review still called, code never executed.

Done when: all tests green, `sandboxName()` logged, nothing else in the app changes behaviour with the flag off.

### Risks
- False positives block honest code (a class named `File` in a solution). Reasons are shown, so the candidate
  understands; keep the list as above, do not widen it.
- On Windows a host JVM cannot limit total process memory (no job objects); `-Xmx`/metaspace/stack caps are what we
  have. Network and file access stay possible with the local runner; only Docker closes that.
- Docker on Windows needs Docker Desktop with the temp folder shareable. To check by hand after installing Docker.

### ARCHITECTURE.md (after the phase lands)
- Section 3 `grading` row: add `SourceGuard`, `Sandbox`, `LocalSandbox`, `DockerSandbox`.
- Section 4.4 step 3 and section 8: blocked APIs, new JVM flags, optional container. Section 9: the
  `code-runner.docker.*` settings. Section 10: update the isolation bullet ("isolated only with
  `code-runner.docker.enabled`; Docker was not installed on the dev machine on 2026-12-15").
- Decision: **2026-12-15: Untrusted code is screened and run with tighter limits; Docker is optional.** Decision as
  above. Reason: candidate and model code ran with file and network access. Alternatives rejected: SecurityManager
  (removed in later JDKs), compiling in the container, a shared long-lived container.

### README (backend-subagent)
Replace the "Note" section: "Candidate code is screened for dangerous APIs (processes, files, network, reflection,
System.exit) and runs in a separate JVM with time, memory, stack and CPU limits. For real isolation, install Docker
and set `code-runner.docker.enabled: true` (no network, read-only file system, memory and process limits)."

---

## Phase 2: C + G. Code editor and keyboard accessibility (frontend only)

### Decision
A small `CodeEditor` component (plain `<textarea>` plus a line-number gutter, no library) replaces the raw textarea,
so `AssessmentComponent.js` stops growing. Level cards become **native radio inputs** inside label cards (arrow
keys, Space and grouping come from the browser; no ARIA re-implementation). Multiple-choice shortcuts are one
`keydown` listener on `document`, active only while answering. Time warnings go to one visually hidden
`aria-live="assertive"` region.

Rejected: CodeMirror/Monaco (a library, CDN weight, user asked for none); `role="radio"` divs with roving tabindex
(more code than native radios for the same result).

### Frontend tasks (frontend-subagent)

**1. New `src/main/resources/static/js/components/CodeEditor.js`**: global `const CodeEditor`.
- Props: `modelValue` (String), `readonly` (Boolean), `id` (String), `describedby` (String). Emits
  `update:modelValue`. Use in the parent with `v-model`.
- Template: `.code-editor-wrap` (flex) with `<div class="code-gutter" aria-hidden="true">` (one line number per line,
  computed from `modelValue.split('\n').length`) and `<textarea class="code-editor" wrap="off" spellcheck="false">`
  with `:id`, `:aria-describedby`, `:readonly`. Gutter scroll follows the textarea's `scroll` event (`scrollTop`).
  Gutter and textarea share font, font size, line height and top padding (set an explicit `line-height`).
- Edits: insert with `document.execCommand('insertText', false, text)` so Ctrl+Z keeps working; if it returns false,
  fall back to `setRangeText` and emit `update:modelValue` yourself. Always emit after an edit.
- Keys (only when not `readonly`):
  - Tab: insert 4 spaces; with a multi-line selection, indent every selected line by 4.
  - Shift+Tab: remove up to 4 leading spaces from the current or every selected line.
  - Enter: new line with the current line's leading whitespace; one level (4 spaces) more if the last non-space
    character before the caret is `{`; if the character right after the caret is `}`, put it on its own line at the
    original indent, caret on the indented middle line.
  - Auto-close: `(`, `[`, `{` insert the pair; `"` and `'` insert a pair only if the previous character is not a
    letter, digit or backslash. With a selection, an opener wraps the selection. Typing a closer when the next
    character is that same closer only moves the caret. Backspace between an empty pair deletes both.
  - **Esc then Tab leaves the editor** (WCAG 2.1.2): Esc arms an `escaped` flag; while armed, Tab and Shift+Tab are
    not intercepted (the browser moves focus); any other key, a click or blur disarms it. While armed, show a small
    status line under the editor: "Tab now moves to the next control" (`aria-live="polite"`).
  - With `readonly`, no key is intercepted (Tab moves focus).
- **2. `index.html`**: add `<script src="/js/components/CodeEditor.js"></script>` **before** `AssessmentComponent.js`.

**3. `AssessmentComponent.js`**
- Register `CodeEditor`; replace the textarea with `<code-editor :id="'code-' + codingIndex"
  describedby="editor-hint" v-model="codingAnswers[codingIndex]" :readonly="!!result">`. Turn the
  "Your solution (Java)" paragraph into `<label class="label" :for="'code-' + codingIndex">`. Delete `insertTab`.
- Editor hint (`id="editor-hint"`), while answering: "Implement the method in `class Solution`. Don't add a main
  method or read input[: your class is run against hidden tests]. Tab indents and Shift+Tab outdents; press Esc, then
  Tab, to leave the editor."
- Shortcuts: `mounted` adds `document.addEventListener('keydown', this.onShortcut)`; `unmounted` removes it.
  `onShortcut` does nothing when: `section !== 'mc'`, `awayWarning`, `confirmingAdvance`, `advancing`,
  `endingForLeaving`, any of Ctrl/Alt/Meta pressed, or the event target is a `textarea`, a text-like `input`, a
  `select` or contenteditable (radio inputs are allowed). Keys: `a`-`d` (any case) and `1`-`4` select that option
  (only while `!result`); `Enter` calls `nextFromQuestion()` when `result || isAnswered(mcIndex)`, except when the
  target is a button or link (the browser already clicks those). `preventDefault()` only for handled keys.
- When `confirmingAdvance` becomes true, focus its confirm button (`$nextTick`, a `ref`).
- Footer hint (both states): `<kbd>A</kbd>–<kbd>D</kbd> or <kbd>1</kbd>–<kbd>4</kbd> to choose, <kbd>Enter</kbd> for
  next`, plus the existing "Select an answer to continue" while unanswered.
- Question dots: `:aria-label` = "Question N, " + state, where state is "current" / "answered" / "not answered" /
  "locked" (disabled) while answering and "correct" / "incorrect" after submitting; `:aria-current="i === mcIndex ?
  'step' : null"`. Wrap the dots in `<nav aria-label="Questions">`.
- Time warnings: one `<div class="sr-only" aria-live="assertive" aria-atomic="true">{{ liveMessage }}</div>`
  rendered for the whole assessment (outside `v-if` branches). In `tick()`, per section: when `remainingMs` first
  drops to `TIMER_WARNING_MS` or below, set "5 minutes left for the {section name}."; when it first drops to
  `TIMER_URGENT_MS` or below, "1 minute left for the {section name}.". Each once per section (reset in
  `applyTiming` when the section changes). Skip a warning when the section's limit is not longer than that threshold
  (with `assessment.time-scale` a section can be shorter than 5 minutes).

**4. `SeniorityComponent.js`**
- Wrap the cards in `<fieldset class="level-group">` with `<legend class="sr-only">Seniority level</legend>`. Each
  card becomes `<label class="card-box selectable" :class="{ selected }">` containing
  `<input type="radio" class="sr-only level-radio" name="level" :value="level.value" v-model="selected">` followed by
  the existing content. Remove the `@click` on the div.
- Visible focus: `.card-box:has(.level-radio:focus-visible)` (supported by current Chrome, Edge, Firefox and
  Safari) gets a 3px `var(--primary)` outline with an offset; the selected card keeps its `selected` style.
- The rules checkbox stays as is.

**5. `css/style.css`**: `.sr-only` utility (standard clip pattern); `.code-editor-wrap`, `.code-gutter` (muted
colour on `var(--bg-dark)`, right-aligned, `user-select: none`, same font as `.code-editor`), `.code-editor` gets
`white-space: pre; overflow: auto; line-height: 1.5`; `.editor-escape-note`; `fieldset.level-group` reset (no border,
padding 0, uses the existing `.dashboard-grid` layout); `:focus-visible` outlines for `.card-box`, `.question-dot`,
`.option`; `kbd` style.

**6. README** (frontend-subagent): under Features add "Keyboard friendly: A–D or 1–4 choose an answer and Enter goes
on; the code editor keeps indentation and closes brackets; Esc then Tab leaves the editor."

### Tests
No JS test runner exists. Checklist for the reviewer and the user (by hand in the browser):
- Editor: line numbers stay aligned when scrolling a 100-line answer; Enter after `{` indents; `}` lands on its own
  line; Shift+Tab outdents a multi-line selection; Ctrl+Z undoes an auto-close; Esc, Tab reaches the next button;
  after submitting, Tab leaves the read-only editor directly.
- Multiple choice: `b` selects option B; `3` selects C; Enter goes next only when answered; typing in the editor never
  triggers shortcuts; shortcuts dead while the "you left" dialog or the advance confirm is open; leaving and coming
  back to the page does not double-register the listener (check `unmounted`).
- Screen reader (NVDA or Narrator): level radios announce "Junior, radio button, 1 of 3"; dots announce state;
  5-minute and 1-minute warnings announced once each per section.
- `processResources` succeeds (static files copied).

### Risks
- `document.execCommand` is deprecated but still supported for `insertText` in Chrome, Edge and Firefox; the fallback
  keeps editing working, only undo is lost there.
- `wrap="off"` changes the look of long lines (horizontal scroll instead of wrapping); needed for aligned line numbers.

### ARCHITECTURE.md (after the phase lands)
- Section 7: add `CodeEditor.js` to the load order (before `AssessmentComponent`); note the shortcut listener and the
  live region.
- Decision: **2026-12-15: A textarea-based code editor and native keyboard support.** Reason: the Tab key trapped
  keyboard users in the editor (WCAG 2.1.2), the level cards were mouse-only, and there was no editor help.
  Alternatives rejected: an editor library; ARIA radio roles on divs.

---

## Phase 3: B. Verify code-snippet answers by running them (backend only)

### Decision
For code questions of kind **predict the output**, **trace a value** and **compile or run outcome** (the kind comes
from the *plan*, not from the model's `kind` field), the server builds a runnable program from the snippet, runs it
twice through `CodeRunner`, and compares the result with `correctAnswer` and the wrong answers. **Only strong
evidence counts**: a verdict is `MATCH`, `MISMATCH` or `SKIPPED`, and anything uncertain is `SKIPPED`. A `MISMATCH` is
a rule problem: it goes first into the existing rewrite, and a rewritten version must pass the check too. No LLM
calls are added. Cost: about 2 s per snippet (one compile, two short runs), at most 3 snippets plus rewrites.

If a question still mismatches after the rewrite: when the actual output equals one of its wrong answers, the server
swaps them (that wrong answer becomes the correct one, the old correct answer becomes a wrong answer) and replaces the
explanation with "Running this code prints: X." (a true, if short, explanation); otherwise it throws
`AssessmentGenerationException` like every other rule failure. Reason: a minutes-long generation should not fail
when the server already knows the right answer.

Rejected: asking the model to re-check (adds LLM calls); flagging every unequal answer (descriptive answers such as
"It prints 3, then 4" would be flagged falsely).

### Backend tasks (backend-subagent)

**1. New `src/main/java/interviewer/inw/assessment/SnippetProgram.java`** (package-private, pure, no I/O)
- `static Optional<String> build(String code)` -> the source to compile, or empty when the snippet cannot be run.
  Empty when: code is blank; it looks like SQL (first word SELECT/INSERT/UPDATE/DELETE/CREATE/WITH/ALTER, any case);
  it has an `import` outside `java.`; it uses an annotation other than `@Override`, `@FunctionalInterface`,
  `@SuppressWarnings`, `@SafeVarargs`, `@Deprecated` (Spring/JPA snippets cannot compile here);
  `SourceGuard.violation` is present.
- Always prepend `import java.util.*; import java.util.function.*; import java.util.stream.*;
  import java.util.concurrent.*; import java.util.concurrent.atomic.*; import java.math.*;` (models forget imports)
  and move the snippet's own imports to the top. Remove a `package` line.
- Case A, snippet declares `static void main(`: run the type that declares it: remove top-level `public` modifiers
  (reuse the regex idea in `JudgeProgram.TOP_LEVEL_PUBLIC`) and make that type `public` (the last top-level
  `class|record|enum|interface` declaration before the `main`), so `CodeRunner` names the file after it.
- Case B, snippet declares a type or a method but no `main`: empty (we do not know what to call).
- Case C, statements only: wrap into `public class Main { public static void main(String[] args) throws Exception {
  ... } }`.
- `static boolean nondeterministic(String code)`: true for `Thread`, `Executor`, `CompletableFuture`,
  `parallelStream`, `.parallel()`, `Random`, `Math.random`, `ThreadLocalRandom`, `UUID`, `currentTimeMillis`,
  `nanoTime`, `.now(`, `System.in`, `hashCode()`, `identityHashCode`, `wait(`, `notify`.
- `static Outcome expected(String answerText)`: classifies an answer: `COMPILE_ERROR` if it mentions compil (compile
  error, does not compile, compilation fails); `EXCEPTION` with the simple class name if it names
  `\w+(Exception|Error)`; else `OUTPUT` with the text after stripping a leading "It prints", "Prints", "Output:",
  "The output is", surrounding quotes or backticks.
- `static String normalize(String text)`: collapse every whitespace run (including line breaks) to one space, strip.

**2. New `src/main/java/interviewer/inw/assessment/SnippetVerifier.java`** (package-private, holds `CodeRunner`)
- `record Verdict(Status status, String actual, String problem, int wrongAnswerIndex)`; `enum Status { MATCH,
  MISMATCH, SKIPPED }`; `wrongAnswerIndex` = index of the wrong answer equal to the actual result, or -1.
- `static final Set<String> KINDS = Set.of("predict the output", "trace a value", "compile or run outcome")`.
- `Verdict verify(String kindName, LlmMultipleChoice q)`: SKIPPED if the kind is not in `KINDS`, the code runner is
  unavailable, `build` is empty or `nondeterministic`. Otherwise `codeRunner.execute(source, List.of("", ""))`.
  SKIPPED if the two runs differ, either run is `TIMEOUT` or `OUTPUT_LIMIT`, or output contains `@[0-9a-f]{5,}`
  (identity `toString`).
- Comparison (normalize everything):
  - *predict the output* and *trace a value*: actual = stdout (for trace a value, also try its last non-empty line).
    MATCH if it equals the correct answer. MISMATCH if it equals a wrong answer, or the run crashed while the correct
    answer names no exception (problem names the exception). Otherwise SKIPPED.
  - *compile or run outcome*: actual outcome = compile error (first error message), exception (simple class name from
    the first stderr line, e.g. `Exception in thread "main" java.lang.ArithmeticException`) or output. MATCH if the
    category (and the exception class, if both name one) agrees with the correct answer. MISMATCH if the code compiles
    and runs while the correct answer says compile error; if exception classes differ; if output differs and equals a
    wrong answer. A compile error is evidence only if its message is not one of the wrapping artefacts: "cannot find
    symbol", "package ... does not exist", "is ambiguous", "class, interface, enum, or record expected"; for those,
    SKIPPED unless the correct answer also says compile error (MATCH).
- `problem` text (quoted in the rewrite prompt, at most 200 characters, no hidden data involved):
  `the correct answer is wrong: running this code prints "<actual, cut to 80 chars>"` /
  `the correct answer is wrong: this code throws <Exception>` /
  `the correct answer is wrong: this code does not compile (<message, cut>)` /
  `the correct answer is wrong: this code compiles and runs`.
- Log every MISMATCH at INFO with the question start; SKIPPED reasons at DEBUG.

**3. `AssessmentGenerator.java`** (glue only, keep it short)
- Constructor builds `new SnippetVerifier(codeRunner)` (like `QuestionReviewer`).
- In `improve()`: right after the rule problems, for every CODE slot verify with the plan's kind
  (`plan.codeQuestions().get(slot.index()).kind().name()`); a MISMATCH adds its problem to that slot's list in
  `toRewrite` and adds the slot to `broken`. Rule problems and mismatches come before soft problems and reviews.
- In `rewrite()`: a CODE candidate is used only if its verdict is not MISMATCH (add the problem to `remaining`).
- After the rewrite, for each broken CODE slot whose current question still mismatches: if `wrongAnswerIndex >= 0`,
  swap (new `LlmMultipleChoice` with correct and that wrong answer exchanged, explanation "Running this code prints:
  <actual>.", mistake text of the swapped wrong answer: "Traced the code incorrectly."), log INFO; else throw
  `AssessmentGenerationException("The model returned a question with a wrong answer. Please try again.")`.
- Keep the verdict per slot (a `Map<Slot, Verdict>`) so phase 6 can tell which questions were checked by running.

### Tests
- New `SnippetProgramTest`: statement fragment wrapped and compilable; class with `main` (non-public) made public;
  methods without main -> empty; SQL -> empty; `@Transactional` -> empty; `import org.springframework` -> empty;
  `ProcessBuilder` -> empty; `nondeterministic` for threads and Random; `expected()` for "Compilation error",
  "Throws ArithmeticException", "It prints `3 4`"; `normalize` of multi-line output.
- New `SnippetVerifierTest` (real `CodeRunner`): predict-output MATCH; MISMATCH where the output equals a wrong answer
  (index set); descriptive answer "It prints the numbers from 1 to 3 in order" -> SKIPPED, not MISMATCH;
  compile-or-run: genuine compile error (`final int x = 1; x = 2;`) MATCH with "Compilation error", MISMATCH with
  "Prints 2"; code compiles but answer says compile error -> MISMATCH; `ArithmeticException` vs answer
  `NullPointerException` -> MISMATCH; infinite loop -> SKIPPED; `new Thread` -> SKIPPED; other kinds -> SKIPPED.
- `AssessmentGeneratorFlowTest`: (a) a code question with a wrong key is sent to the rewrite first and the corrected
  rewrite is used; (b) rewrite still wrong and actual equals a wrong answer -> swapped, explanation replaced;
  (c) still wrong with no matching wrong answer -> `AssessmentGenerationException`; (d) review disabled: check still
  runs (it is a rule check).

Done when: tests green; generation of a full assessment in `AssessmentGeneratorFlowTest` makes no extra LLM call
when snippets are correct.

### Risks
- Wrapper artefacts could produce false MISMATCHes; the artefact list and "SKIPPED when unsure" keep this rare. Watch
  the INFO log "MISMATCH" lines in the first real runs and report any false ones.
- With Docker enabled (phase 1) each snippet costs about 2 container starts (~2-4 s).

### ARCHITECTURE.md (after the phase lands)
- Section 3: add `SnippetProgram`, `SnippetVerifier`. Section 4.2 "Checks": add the run check for the three kinds,
  verdicts, the swap fallback.
- Decision: **2026-12-15: Answers of runnable code questions are checked by running the code.** Reason: the 7B model
  sometimes traces code wrongly, so the answer key was wrong; running the snippet is free compared with a model call.
  Limits: only three kinds; snippets that need context, libraries, threads or randomness are skipped; only strong
  evidence flags a question. Alternatives rejected: an extra model check; flagging every unequal answer.

### README (backend-subagent)
In the multiple-choice bullet add: "Answers to code questions that predict output, a value or a compile/run outcome
are checked by actually running the code."

---

## Phase 4: A. Background generation with progress

### Decision
Generation becomes a **job** run by a new `GenerationJobs` service on one dedicated thread (one generation at a time
for the whole app; the LLM is one slot anyway). The session stores only the job id (`generationJob`); the job object
(status, stage, result) lives in `GenerationJobs`' map. `POST` checks LM Studio with `GET {base}/models` (short
timeouts) and fails fast with 502, then queues the job and returns 202. The page polls `GET` every 2 s. When the job is
`DONE`, the page calls `POST /api/assessment/start`, which puts the `StoredAssessment` in the session and **starts the
clock then** (not when generation finished, the candidate may be away). Cancel is cooperative: the generator reports
each stage through a callback that throws `GenerationCancelledException` once the job is cancelled, and the job's
thread is interrupted so a waiting or running LLM request ends.

Grading and generation share the model through `LlmClient`'s fair semaphore (unchanged). The status tells the page
when the model is busy grading (`modelBusy`), so a slow start is explained.

The old synchronous `POST /api/assessment?level=` is removed (the page is its only client).

Rejected: SSE/WebSocket (polling already exists for grading and is enough at 2 s); writing the result into the
HTTP session from the background thread (the request thread should own session writes, and the clock must start when
the questions appear); a job per session without a global queue (parallel generations would only wait on the LLM
semaphore and interleave, so every candidate waits longer).

### Contract

All under signed-in auth; errors are `{"message": "..."}`.

`GenerationStatus` (response body of the generation endpoints):
```json
{
  "jobId": "3b0c7e0e-...",
  "level": "mid",
  "levelLabel": "Mid-Level",
  "status": "QUEUED | RUNNING | DONE | FAILED | CANCELLED",
  "source": "GENERATED",
  "stages": [
    {"key": "WRITING_QUESTIONS", "label": "Writing the multiple-choice questions", "state": "done"},
    {"key": "CHECKING_QUESTIONS", "label": "Checking the questions", "state": "done"},
    {"key": "REVIEWING", "label": "Reviewing the questions", "state": "current"},
    {"key": "REWRITING", "label": "Rewriting flagged questions", "state": "pending"},
    {"key": "WRITING_CODING", "label": "Writing the coding questions", "state": "pending"},
    {"key": "TESTING_CODING", "label": "Testing the coding questions", "state": "pending"}
  ],
  "stageLabel": "Reviewing the questions",
  "elapsedSeconds": 95,
  "typicalSeconds": 240,
  "queuePosition": null,
  "modelBusy": false,
  "message": null
}
```
- `state`: `pending | current | done | skipped`. When a stage starts, every earlier stage not `done` becomes
  `skipped` (e.g. `REWRITING` when nothing was flagged, `REVIEWING` when the review is off). At `DONE` all remaining
  are `skipped`. The page hides `skipped`.
- `stageLabel`: label of the current stage; null unless `RUNNING`. `elapsedSeconds`: since the job was created
  (server `Clock`). `typicalSeconds`: average duration of the last 5 successful generations of this level since
  startup, null if none. `queuePosition`: 1-based while `QUEUED`, else null. `modelBusy`: true when grading is
  queued or running (`GradingService.backlog() > 0`). `message`: user-safe error text when `FAILED`, else null.
- `source`: `GENERATED` in this phase; phase 7 adds `READY` and `BANK`.

| Method, path | Request | Success | Errors |
|---|---|---|---|
| `POST /api/assessment/generation?level={junior\|mid\|senior}` | none | **202** new job; **200** when this session already has a QUEUED, RUNNING or DONE job of the same level (resume, e.g. after a refresh) | 400 unknown level; 409 `{"message": "An assessment for the Senior level is already being prepared. Cancel it first.", "level": "senior"}` when a QUEUED/RUNNING job of another level exists (a DONE, FAILED or CANCELLED one of another level is discarded and a new job starts); 502 LM Studio unreachable (`"Cannot reach LM Studio at http://localhost:1235/v1. Start its local server and load the model 'qwen2.5-coder-7b-instruct'."`) or model missing (`"LM Studio is running but the model '...' is not available. Load it and try again."`); 503 `"The server is busy preparing other assessments. Please try again in a few minutes."` when the queue (4) is full |
| `GET /api/assessment/generation` | none | 200 `GenerationStatus` of this session's job | 404 `"No assessment is being prepared."` |
| `DELETE /api/assessment/generation` | none | 204; a QUEUED job is removed, a RUNNING one cancelled; the session forgets the job | 404 as above |
| `POST /api/assessment/start` | none | 200 `AssessmentView` (exactly today's create response: `id, level, levelLabel, multipleChoiceQuestions, codingQuestions, timing`); `mc` clock starts now; job removed; replaces any assessment in progress, clears `assessmentFocus` | 404 no job; 409 `"The assessment is not ready yet."` when QUEUED/RUNNING; 409 with the failure message when FAILED; 409 `"Preparing the assessment was cancelled."` when CANCELLED |
| ~~`POST /api/assessment?level=`~~ | removed | | |

Order of a `POST` (this phase): validate level -> handle the session's existing job (resume / 409 / discard) ->
`llmClient.checkAvailable()` -> submit -> 202.

### Backend tasks (backend-subagent)

**1. `llm/LlmClient.java`**: add `public void checkAvailable()`: `GET {base}/models` through a separate `RestClient`
(connect timeout 3 s, read timeout 5 s), **not** through the `oneAtATime` semaphore. Unreachable -> `LlmException`
(message above); 2xx but `data[].id` does not contain `llm.model` -> `LlmException` (model message above); any other
status -> `LlmException("LM Studio answered HTTP <code> to the model check.")`. Also make `send` keep working when
the calling thread is interrupted (it already releases the semaphore in `finally`; an interrupt during the HTTP call
surfaces as `ResourceAccessException`, which is fine; just make sure the interrupt flag is restored).

**2. New `assessment/GenerationStage.java`**: enum `WRITING_QUESTIONS, CHECKING_QUESTIONS, REVIEWING, REWRITING,
WRITING_CODING, TESTING_CODING`, each with its label (texts as in the contract).
**3. New `assessment/GenerationProgress.java`**: `@FunctionalInterface public interface GenerationProgress { void
stage(GenerationStage stage); GenerationProgress NONE = s -> {}; }` (may throw `GenerationCancelledException`).
**4. New `assessment/GenerationCancelledException.java`**: `RuntimeException`.

**5. `AssessmentGenerator.java`**: new `generate(Seniority, GenerationProgress)`; `generate(Seniority)` calls it
with `NONE`. Report: `WRITING_QUESTIONS` before call 1; `CHECKING_QUESTIONS` before the rule checks and snippet runs;
`REVIEWING` before the review call (only if enabled); `REWRITING` before the rewrite call (only if called);
`WRITING_CODING` before call 2; `TESTING_CODING` before the reference runs. `rewrite()`'s catch and
`QuestionReviewer.review`'s catch must rethrow `GenerationCancelledException`, and must not swallow an interrupt
(if `Thread.interrupted()` is true after a failure, throw `GenerationCancelledException`).

**6. New `assessment/GenerationJobs.java`** (`@Service`)
- Single platform daemon thread `generation-0`, `ThreadPoolExecutor(1, 1, ..., new ArrayBlockingQueue<>(4))`.
  Package-private constructor that takes an `ExecutorService`, so tests can control execution.
- Job object `GenerationJob` (package-private class, synchronized state): id, level, status, source, createdAt,
  current stage, done/skipped stages, failure message, result `GeneratedAssessment`, `Future<?>`, finishedAt.
- `GenerationStatus start(Seniority level, String currentJobId)` returns the new or resumed job (the controller does
  the session part); `Optional<GenerationJob> find(String id)`; `boolean cancel(String id)`;
  `Optional<GeneratedAssessment> claim(String id)` atomically takes a DONE job's result and removes the job (second
  call is empty); `int backlog()`.
- Running a job: status RUNNING, call `generator.generate(level, stage -> { check cancelled -> throw; record stage
  })`. Success -> DONE, record duration for `typicalSeconds`. `LlmException` and
  `AssessmentGenerationException` -> FAILED with their (safe) message; `GenerationCancelledException` or a failure
  after cancel -> CANCELLED; any other exception -> FAILED "Preparing the assessment failed. Please try again." (log
  WARN with stack trace).
- Expiry: on every call, remove jobs finished (DONE, FAILED, CANCELLED) more than 30 minutes ago. Times from the
  injected `Clock`.
- `@PreDestroy`: `shutdownNow()`.

**7. New `assessment/GenerationController.java`** (`@RestController @RequestMapping("/api/assessment/generation")`):
the three endpoints above; session attribute key `generationJob` (String job id). Maps `LlmException` to 502
(own `@ExceptionHandler`, like `AssessmentController`). Builds `GenerationStatus` (record `GenerationStatus` +
`StageView` in that file or a new `GenerationStatus.java`).

**8. `AssessmentController.java`**: remove `create` and the `AssessmentGenerator` dependency; add
`GenerationJobs`. New `POST /start` (`start(HttpSession)`): read `generationJob` from the session, `claim` it, then
the same code as the old `create` (extract it into a package-private `begin(HttpSession, Seniority,
GeneratedAssessment)` that tests can call), remove `generationJob` from the session. Errors as in the contract.

**9. `grading/GradingService.java`**: field type `ThreadPoolExecutor`; `public int backlog()` = queue size + active
count.

### Frontend tasks (frontend-subagent), after the backend contract is merged

**1. New `static/js/components/GenerationProgress.js`**: global `const GenerationProgress`.
- Props: `level` (the `SENIORITY_LEVELS` entry), `limits` (the `limitMinutes` result or null). Emits `ready` with
  the `AssessmentView`.
- On `created`: `POST /api/assessment/generation?level=`. 200/202 -> show and start polling `GET` every 2 s
  (`GENERATION_POLL_INTERVAL_MS = 2000`, global const in this file). 409 -> show its message with a button "Cancel it
  and start {label}" (DELETE, then POST again). 502 and 503 -> error box with "Try Again". 401 -> the usual
  sign-out + `/login`. Network error -> "Could not reach the server. Please try again."
- Display: heading "Preparing your {label} assessment…", the visible stages as a list (`done` ✓, `current` with the
  small spinner, `pending` muted; `skipped` hidden), elapsed `m:ss` ticking every second locally from
  `elapsedSeconds` (re-synced on each poll), "usually about N minutes" when `typicalSeconds`, `queuePosition` text
  "Waiting for another assessment to finish (position N)", `modelBusy` note "The AI is also grading a submitted
  assessment, so this may take a little longer.", and the existing time-limit paragraph (from `limits`). The stage
  list is an `<ol>` with `aria-live="polite"` on the current stage text only.
- Cancel button: `DELETE`, stop polling, `$router.push('/interview/seniority')`.
- `DONE` -> stop polling, `POST /api/assessment/start` -> emit `ready(view)`. A 409/404 there -> error box with
  "Try Again" (restarts with POST). `FAILED` -> error box with `message` and "Try Again". `CANCELLED` (e.g. another
  tab cancelled) -> "Preparing was cancelled." with "Start again". `GET` 404 while polling -> "The assessment being
  prepared was lost (the server may have restarted). Please try again."
- Public method `isActive()` (QUEUED/RUNNING). `unmounted`: stop timers; if still active and the page is not being
  unloaded (not a refresh), send `DELETE` with `keepalive: true`, so leaving the page frees the model. A refresh
  keeps the job (the next POST of the same level resumes it).
**2. `index.html`**: script tag for `GenerationProgress.js` before `AssessmentComponent.js` (after `CodeEditor.js`).
**3. `AssessmentComponent.js`**: replace the `loading` box with `<generation-progress v-if="preparing"
:key="generationKey" ref="generation" :level="level" :limits="levelMinutes" @ready="onReady">`. `loadAssessment`
becomes: reset state as today, `preparing = true`, `generationKey++`. `onReady(view)` holds today's success code
(`assessment = view`, answers init, `applyTiming`), `preparing = false`. The error block's "Try Again" calls
`loadAssessment`. `beforeRouteLeave`: when `$refs.generation && $refs.generation.isActive()`, confirm "Stop preparing
the assessment? The work done so far is lost." (use `ownDialogOpen` like today).
**4. `css/style.css`**: `.generation-stages` list, stage states, elapsed line.

### Tests (backend)
- New `GenerationJobsTest` (fake generator that reports stages and waits on latches; `MutableClock` like
  `AssessmentControllerTest`): stages done/current/skipped; cancel while RUNNING -> next `stage()` throws, status
  CANCELLED, thread interrupted; cancel while QUEUED -> never runs; `LlmException` -> FAILED with its message;
  resume same level; claim once; expiry after 30 min; `typicalSeconds` average; queue full -> rejected.
- New `GenerationControllerTest` (mocks): 202 new, 200 resume, 409 other level with `level`, 502 when
  `checkAvailable` throws, 503 when full, GET/DELETE 404 without a job.
- `AssessmentControllerTest`: `@BeforeEach` uses `begin(...)` (or `start` with a mocked `GenerationJobs.claim`);
  new tests: `start` 404 without job, 409 while RUNNING, 200 starts the clock at the claim time, not at generation
  time.
- `AssessmentGeneratorFlowTest`: stages reported in order; `REVIEWING` absent when review is off; a cancel thrown
  from the progress during the rewrite is not swallowed.
- `LlmClientTest` (fake `HttpServer`, existing pattern): `checkAvailable` ok; model missing; server down; does not
  wait for a running `chat` (semaphore not used).

Done when: all tests green; the page shows stages, elapsed time and Cancel; a refresh during generation resumes; the
clock starts only after `start`.

### Order
Backend first (contract + tests), reviewed; then frontend. The frontend can be drafted in parallel against this
contract but merged after.

### Risks
- **Cancelling a running LLM request**: the interrupt closes our HTTP connection; whether LM Studio then stops
  generating must be **checked by hand** (watch LM Studio's log after Cancel). If it keeps going, the next job waits
  until it finishes.
- Jobs live in memory: a restart loses them (the page shows the "lost" message). Same limit as sessions.
- A user who closes the tab leaves a job running until done; it expires 30 minutes later.

### ARCHITECTURE.md (after the phase lands)
- Section 3: `GenerationJobs`, `GenerationController`, `GenerationStage`, `GenerationProgress`,
  `GenerationCancelledException`; `LlmClient.checkAvailable`. Section 4.2 rewritten as a job flow. Section 4.3 table:
  "Create" becomes generation + start. Section 5: new endpoints, removed `POST /api/assessment`. Section 8: new
  status 503 for a full queue. Section 10: remove "Generation is a synchronous request"; add "generation jobs live in
  memory".
- Decision: **2026-12-15: Assessments are prepared by a background job; the clock starts at `start`.** Reason: the
  create request blocked for minutes with no feedback or way to stop it. Alternatives rejected: SSE/WebSocket,
  writing to the session from the job thread, parallel generations.

### README (backend-subagent)
Features: "Live progress while the assessment is prepared (writing, checking, reviewing, coding questions), with
elapsed time and a Cancel button. The app checks that LM Studio is running before it starts."

---

## Phase 5: F. Coding progress on the dashboard

### Decision
Each coding question carries its algorithm pattern (short stable name) and difficulty server-side; they are saved on
`AnswerEvaluation` in two new nullable columns. A new endpoint returns the points history and per-pattern strength.
The chart is a small `PointsChart` component drawing inline SVG.

The pattern is **never sent to the browser during an assessment** (it would hint at the technique);
`CodingQuestionView` stays as it is. It is shown only on the dashboard, after grading.

Pattern names are stable keys: **never rename one**; to retire a pattern, remove it from the list (stored rows keep
their name).

Rejected: storing the long prompt description (not a label, would change with prompt tuning); a chart library;
deriving the pattern later from the code (impossible).

### Contract
`GET /api/learning/progress` (signed in) -> 200:
```json
{
  "history": [
    {"resultId": 7, "completedAt": 1765790000000, "level": "mid", "levelLabel": "Mid-Level", "points": 72}
  ],
  "patterns": [
    {"pattern": "Sliding window", "attempts": 2, "averageScore": 45, "status": "FOCUS", "difficulty": "Medium"}
  ]
}
```
- `history`: only results with a total (`AssessmentPoints.total != null`), the 30 most recent, ordered **oldest
  first**; `completedAt` epoch ms; `points` 0-100.
- `patterns`: DONE evaluations with a non-null pattern, grouped by pattern; `averageScore` = rounded mean of their
  0-100 `score`; `status` uses the topic thresholds (`STRONG` >= 80, `PRACTICE` >= 50, else `FOCUS`, reuse
  `LearningOverview.TopicStatus`); `difficulty` of the most recent one; sorted weakest first, then more attempts first.
- Empty lists when nothing qualifies. Errors: 401 as usual.

### Backend tasks (backend-subagent)
1. `assessment/CodingPatterns.java`: `record CodingPattern(String name, String description)`; every level's list
   becomes `CodingPattern`s with these names (description unchanged): junior: "Running value", "String
   manipulation", "Hash map counting", "Two pointers", "Stack", "Prefix sums", "Sort and scan", "Integer math"; mid:
   "Sliding window", "Binary search", "Grid BFS/DFS", "Intervals", "Top-k heap", "1D dynamic programming",
   "Backtracking", "Hash map with prefix sums"; senior: "2D dynamic programming", "Dijkstra", "Topological sort",
   "Union-find", "Monotonic stack", "Binary search on the answer", "Trie", "Greedy with priority queue".
2. `QuestionPlan.CodingPlan(String difficulty, CodingPattern pattern)`; `describeCoding` uses
   `pattern.description()` (prompt text unchanged).
3. `GeneratedAssessment.CodingQuestion`: add `String pattern` (the name) after `difficulty`. Javadoc: never sent to
   the browser. `AssessmentGenerator.toCodingQuestion(q, CodingPlan plan)` fills difficulty and pattern name.
4. `learning/AnswerEvaluation.java`: nullable `@Column(length = 60) String pattern`, `@Column(length = 20) String
   difficulty`; set by a new constructor `AnswerEvaluation(AnswerType, String answer, String pattern, String
   difficulty)`; getters.
5. New `learning/CodingAnswer.java`: `public record CodingAnswer(String answer, String pattern, String difficulty)`.
   `LearningService.record(..., List<CodingAnswer> codingAnswers, ...)` replaces `List<String>`.
   `AssessmentController.finish` builds them from `stored.assessment().codingQuestions()`.
6. New `learning/LearningProgress.java` (records `LearningProgress`, `HistoryPoint`, `PatternSummary`);
   `LearningService.progress(String username)` using `findAllWithEvaluationsForUser` (sort in Java);
   `LearningController`: `@GetMapping("/progress")`.

DB: two new nullable columns on `answer_evaluations` (`pattern`, `difficulty`); `ddl-auto: update` adds them; old
rows stay null and are left out of `patterns`. No enum column, so no `EnumCheckConstraints` change.

### Frontend tasks (frontend-subagent)
1. New `static/js/components/PointsChart.js`: global `const PointsChart`. Prop `points` (the `history` list).
   Inline `<svg viewBox="0 0 600 220" role="img" :aria-label="summary">` (summary e.g. "Points over your last 6
   assessments, from 48 to 72"). Y axis 0-100 with grid lines at 0/25/50/75/100 and labels; X by index (evenly
   spaced; the first and last date under the axis, `toLocaleDateString`); a `<polyline>` in `var(--primary)` and a
   `<circle>` per point with a `<title>` ("12 Dec 2026 · Mid-Level · 72 points"). One point: only the circle. Below
   the chart a `<details><summary>Show as table</summary>` table (date, level, points) for screen readers and
   precise values. Colours via CSS classes using the CSS variables.
2. `index.html`: script tag for `PointsChart.js` **before** `DashboardComponent.js`.
3. `DashboardComponent.js`: new section "Coding Progress" under "Your Feedback": loads `GET /api/learning/progress`
   in `created` with its own `progressLoading`/`progressError`. Shows `<points-chart>` when `history.length`, else
   "Finish an assessment to see your points over time." Pattern list like the topic list (name, difficulty chip,
   status badge with `TOPIC_STATUS_LABELS`, `averageScore` %, score bar, "N attempts"); empty with history present:
   "Algorithm patterns are tracked from your next assessment on." Loading text and error alert as in the feedback
   section. 401 -> sign-out + `/login` as today.
4. `css/style.css`: `.points-chart`, axis/grid/line/point classes, `.pattern-list`.
5. README (frontend-subagent, same phase): Features: "Dashboard shows your points over time and your strength per
   algorithm pattern."

### Tests (backend)
- `LearningServiceTest` (new; mock repositories, build entities in memory): history only graded results, oldest
  first, capped at 30; pattern averages, thresholds, sort order; null-pattern evaluations ignored.
- `QuestionPlanTest`: two coding plans have different pattern names; names are unique per level.
- `AssessmentGeneratorTest`/`FlowTest`: `CodingQuestion.pattern` equals the plan's pattern name; the coding prompt
  still contains the description, not the name.
- `AssessmentControllerTest`: `record` gets `CodingAnswer`s with pattern and difficulty; `AssessmentView` JSON has no
  `pattern` (assert `CodingQuestionView` has no such component).
- Fix every `new CodingQuestion(...)` in tests (one more argument).

### Order
Backend first (endpoint + tests), then frontend.

### Risks
- Only assessments taken after this phase have patterns; the empty-state text covers it.

### ARCHITECTURE.md (after the phase lands)
- Section 3: `CodingAnswer`, `LearningProgress`; `CodingPatterns` names. Section 4.5: progress endpoint. Section 5:
  `GET /api/learning/progress`. Section 6: two columns on `answer_evaluations`. Section 7: `PointsChart.js` in the
  load order. Section 8: pattern is never sent during an assessment.
- Decision: **2026-12-15: Coding results are tracked per algorithm pattern; points over time as inline SVG.**
  Reason: the user wanted to see coding progress, and topics only cover multiple choice. Pattern names are stable
  keys. Alternatives rejected: a chart library; storing the prompt description.

---

## Phase 6: D1. Question bank: store checked questions (backend only)

### Decision
New feature package **`interviewer.inw.bank`** (entities, repositories, service): the bank has its own tables and
lifecycle and does not fit `assessment` (generation) or `learning` (a user's results). To avoid a new package cycle,
`assessment` defines a small interface **`assessment/AssessmentStore`** that `bank.QuestionBank` implements;
`bank` depends on `assessment` and `user`, never the other way round.

What is stored:
- **Multiple-choice**: only questions that passed the rule checks, the soft checks, the snippet check (not MISMATCH)
  **and** the review on their first version (`checked = true`). Rewritten questions (never reviewed again), questions
  kept despite a problem, and every question of an assessment whose review was off or failed are not stored.
- **Coding**: questions with at least `MIN_TESTS` hidden tests (the reference ran and gave varied outputs).

Hidden data stays server-side: the reference solution, harness and tests are stored in `TEXT` columns (JSON for
lists) and only ever turned back into `GeneratedAssessment` (session) objects. No controller returns a bank entity.

"Seen" = **served**: a row per user and question is written when `POST /api/assessment/start` hands out the
assessment (not at submit: a candidate who abandons has still seen the questions).

Saving happens in `GenerationJobs` after a successful `generate` (so phase 7's background jobs use the same path); a
failure to save is logged and never fails the job.

Rejected: putting the bank in `assessment` (entities in a generation package; package already has 20+ classes);
marking seen at submit; storing questions as one JSON blob (cannot query by level, kind, topic or pattern);
Flyway migrations (the project uses `ddl-auto: update`; new tables are fine with it).

### Data model (new tables; Hibernate creates them)

`bank_mc_questions` (entity `BankMultipleChoice`)
| column | type | notes |
|---|---|---|
| id | bigint identity | |
| seniority | varchar(20) enum | add to `EnumCheckConstraints.COLUMNS` |
| question_group | varchar(10) | `story`, `code`, `concept` |
| kind | varchar(40) | `QuestionKinds` name |
| asks_what_is_wrong | boolean not null | from the kind |
| topic | varchar(60) | |
| scenario, code, question, explanation | TEXT | scenario/code nullable |
| correct_answer | TEXT | |
| wrong_answers | TEXT | JSON array of 3 strings |
| verified_by_run | boolean | snippet verdict MATCH |
| content_hash | varchar(64) unique | SHA-256 of normalized scenario + code + question |
| retired | boolean not null default false | switch a bad question off by SQL |
| created_at | timestamp | |
Indexes: (seniority, question_group), (seniority, topic).

`bank_coding_questions` (entity `BankCodingQuestion`)
| column | type | notes |
|---|---|---|
| id, seniority (enum, add to `EnumCheckConstraints`), difficulty varchar(20), pattern varchar(60), title varchar(200) | | |
| description, constraints, starter_code, harness, reference_solution | TEXT | |
| parameter_names | TEXT | JSON array |
| examples | TEXT | JSON array of `{input, output}` |
| test_cases | TEXT | JSON array of `{input, expectedOutput}` |
| content_hash | varchar(64) unique | SHA-256 of normalized title + description |
| retired, created_at | | as above |
Index: (seniority, pattern).

`bank_servings` (entity `BankServing`)
| column | type | notes |
|---|---|---|
| id | bigint identity | |
| user_id | FK users, not null | |
| mc_question_id | FK bank_mc_questions, nullable | exactly one of the two is set |
| coding_question_id | FK bank_coding_questions, nullable | |
| served_at | timestamp | |
Index: (user_id).

JSON columns use JPA `AttributeConverter`s in `bank/JsonColumns.java` with Jackson 3
(`tools.jackson.databind.json.JsonMapper`, as in `LlmClient`).

### Backend tasks (backend-subagent)
1. `GeneratedAssessment.MultipleChoiceQuestion`: add one last component `QuestionMeta meta`; new nested
   `public record QuestionMeta(String group, String kind, boolean asksWhatIsWrong, boolean checked, boolean
   verifiedByRun, Long bankId) implements Serializable` with `static final QuestionMeta NONE`. `CodingQuestion`: add
   `Long bankId` as the last component. Neither is ever put in a view (`MultipleChoiceView`, `CodingQuestionView`
   unchanged).
2. `AssessmentGenerator`: fill `QuestionMeta` (group from the slot, kind from the plan, `asksWhatIsWrong` from the
   kind, `checked` = never flagged by rules, soft checks, snippet check or review **and** the review completed,
   `verifiedByRun` = verdict MATCH). `mixed()`/`shuffleOptions` must carry the slot's meta along (carry group and
   slot through `LlmMultipleChoice` or keep a parallel list; keep it simple).
   `QuestionReviewer.review` must tell the caller whether the review completed (e.g. return
   `Optional<List<List<String>>>`, empty on failure or incomplete result).
3. New `assessment/AssessmentStore.java`:
   ```java
   public interface AssessmentStore {
       /** Saves the checked questions; returns the assessment with bank ids set on the saved ones. Never throws. */
       GeneratedAssessment save(Seniority level, GeneratedAssessment assessment);
       /** Records that the user was given these questions (those with a bank id). */
       void markServed(String username, GeneratedAssessment assessment);
   }
   ```
4. New package `bank`: `BankMultipleChoice`, `BankCodingQuestion`, `BankServing` (entities), three repositories,
   `JsonColumns`, `QuestionBank` (`@Service implements AssessmentStore`, `@Transactional`). `save`: skip unchecked MC
   and coding with fewer than 3 tests; skip duplicates by `content_hash` (look up first; reuse the existing id so the
   served mark still works); catch and log every exception, returning the input unchanged.
5. `GenerationJobs`: inject `AssessmentStore`; after `generate` succeeds, `assessment = store.save(level,
   assessment)`. `claim(id, username)` calls `store.markServed(username, assessment)`; `AssessmentController.start`
   passes `principal.getName()`.
6. `learning/EnumCheckConstraints.COLUMNS`: add `bank_mc_questions.seniority` and `bank_coding_questions.seniority`.
7. Update every test that builds `MultipleChoiceQuestion`/`CodingQuestion` (use `QuestionMeta.NONE` and `null`).

### Tests
- New `src/test/java/interviewer/inw/bank/QuestionBankTest.java`: `@SpringBootTest` with the in-memory H2 properties
  of `InterviewerApplicationTests` (plus `assessment.pregenerate.enabled=false` from phase 7 on), `@Transactional`:
  checked MC saved, unchecked not; coding with 2 tests not saved; duplicate saved once and the id reused; JSON round
  trip of tests and examples; `markServed` rows; a save failure (e.g. mocked repository throwing) returns the input.
- `AssessmentGeneratorFlowTest`: `checked` false for a rewritten question, for a flagged-but-not-rewritten one and
  for all when the review call fails; true otherwise; meta group/kind correct after mixing and shuffling.
- `GenerationJobsTest`: save called after success, not after failure; `claim` marks served.
- Security test in `AssessmentControllerTest`: serialized `AssessmentView` contains no `meta`, `bankId`, `harness`,
  `referenceSolution`, `testCases`, `pattern`.

Done when: tests green; after one real generation the bank tables have rows (checked by the user, e.g. H2 console or
`psql`), and nothing else behaves differently.

### Risks
- The database now holds reference solutions and hidden tests: anyone with DB access can read them (as with correct
  answers in `question_attempts` today). Acceptable for a local app; note it.
- Bank quality depends on the 7B reviewer; `retired` allows switching off bad questions by hand.

### ARCHITECTURE.md (after the phase lands)
- Section 3: new `bank` row; `AssessmentStore` in `assessment`; dependency direction `bank -> assessment, user`.
- Section 6: the three tables and the relation diagram; section 6 "Not persisted" updated (bank questions are).
- Section 8: bank entities are never serialized.
- Decision: **2026-12-15: Checked questions are kept in a question bank.** As above with reasons and rejections.

---

## Phase 7: D2. Bank-built and pre-generated assessments

### Decision
When a candidate asks for a level, `GenerationJobs.start` tries, in order:
1. **READY**: the pre-generated assessment for that level (one per level, held in memory, generated while idle).
   Used only if none of its bank ids was already served to this user.
2. **BANK**: an assessment built from bank questions **this user has not been served**, if a full valid set exists.
3. **Adopt**: if a background (pre-generation) job for this level is running, the user's session takes it over
   (it stops being a background job; progress is shown as usual).
4. **GENERATED**: a new live job as in phase 4 (only this path checks LM Studio first).
Paths 1 and 2 create a job that is `DONE` at once (`source` `READY`/`BANK`, no stages), so the page needs no new
flow: its first poll (or the POST response itself) is `DONE` and it calls `start`.

**Pre-generation** (`bank/PreGenerator`): every 2 minutes (own single daemon scheduler) and after a job or grading
finishes, if `assessment.pregenerate.enabled`, the app is idle (no user job queued or running,
`GradingService.backlog() == 0`, LM Studio reachable) and some level has no ready assessment, it submits **one
background job** for the first such level (junior, mid, senior) to the same `GenerationJobs` executor. On success the
result goes to the level's ready slot (and its checked questions to the bank, as every job). After a failure, wait 10
minutes before trying that level again. A background job yields: when a user job is submitted for another level it
is cancelled; when grading is waiting, its progress callback pauses (checks every 5 s, at most 15 minutes) before
the next model call, so grading gets the model first.

**Building from the bank** keeps the mix and variety rules of `QuestionPlan`:
- 3 story, 3 code, 4 concept questions of the level; all 10 topics different; within each group all kinds
  different; at most one code question and at most one story question with `asks_what_is_wrong`.
- 2 coding questions of the level with different patterns.
- Only not-retired questions not yet served to this user; candidates shuffled, then a depth-first search with a step
  budget (20,000) fills code, then story, then concept slots. No full set -> path 3/4.
- The chosen questions are mixed with `AssessmentGenerator.mix` order (code, story, concept interleaving) and their
  options freshly shuffled, so the same question has new option positions.

Grading is unchanged: it still receives the `GeneratedAssessment` from the session, which for bank questions was
rebuilt from the stored tests.

Rejected: persisting ready assessments (the bank already persists the questions, so after a restart path 2 usually
works and the slot refills when idle); relaxing the topic rule when the bank is short (Learn from Mistakes relies on
varied topics; generating live is the better fallback); separate threads for background and user jobs (both would
fight for the one model slot); a hybrid of bank multiple choice plus live coding (worth doing later; it needs a
partial generator).

### Contract changes
- `GenerationStatus.source`: `READY | BANK | GENERATED`. For `READY` and `BANK`: `status` `DONE`, `stages` empty,
  `elapsedSeconds` 0. `POST /api/assessment/generation` may answer 202 with `status: DONE`.
- No new endpoint.

### Backend tasks (backend-subagent)
1. `assessment/AssessmentStore`: add `Optional<GeneratedAssessment> build(Seniority level, String username)`.
2. New `bank/BankAssembler.java` (pure, no DB): input the candidate lists (MC per group, coding) as small records,
   output the chosen ids or empty; seeded `Random` for tests. Implements the rules and the search above.
3. `QuestionBank.build`: load candidates with JPQL (`not in` sub-select on `bank_servings` for the user, `retired =
   false`, level), call `BankAssembler`, rebuild `GeneratedAssessment` (options shuffled, `QuestionMeta` with bank
   ids, `CodingQuestion` with tests), in the same order as generated assessments: move the interleaving of
   `AssessmentGenerator.mix` into a public static `GeneratedAssessment.interleave(stories, code, concepts)` and call
   it from both places.
4. `GenerationJobs`: `start(level, username, currentJobId)` follows paths 1-4; `submitBackground(level)`; ready slots
   (`Map<Seniority, GeneratedAssessment>`); `isIdle()`; cancel a background job of another level when a user job is
   submitted; adoption under the job's lock (a job finishing at the same moment goes to the user if adopted, else to
   the ready slot); background jobs' progress callback pauses while `gradingService.backlog() > 0` and throws
   `GenerationCancelledException` when cancelled. `queuePosition` counts every job ahead, including a running
   background job.
5. New `bank/PreGenerator.java` (`@Component`): `@Value("${assessment.pregenerate.enabled:true}")` and
   `@Value("${assessment.pregenerate.idle-check:2m}")`, own `ScheduledExecutorService` (daemon); first check 30 s
   after `ApplicationReadyEvent`, then every `idle-check`; `@PreDestroy` shutdown. Uses `LlmClient.checkAvailable()`
   quietly (one INFO when LM Studio becomes unreachable or reachable, no repeated logs). No hooks from
   `GenerationJobs` or `GradingService` into `PreGenerator` (that would make `assessment` and `grading` depend on
   `bank`); the periodic check is enough.
6. `application.yaml`: `assessment.pregenerate.enabled: true` and `idle-check: 2m` with a comment ("uses the GPU
   while the app is idle; set false to save power").
7. `InterviewerApplicationTests` and every `@SpringBootTest`: property `assessment.pregenerate.enabled=false`.

### Frontend tasks (frontend-subagent)
- `GenerationProgress.js`: when the first response is `DONE` with `source` `READY` or `BANK`, skip the stage list and
  show "Your assessment is ready." briefly while `start` runs (no flash of an empty stage list).
- README (frontend-subagent, same phase): Features: "Assessments are prepared in advance while the app is idle and
  reuse checked questions you have not seen, so most assessments start at once."

### Tests (backend)
- New `BankAssemblerTest`: builds 3/3/4 with distinct topics and kinds, at most one what-is-wrong in code and in
  story; 2 coding patterns differ; returns empty when only 10 topics minus one are available; prefers nothing seen
  (input lists are already unseen); finishes within the step budget on 500 random candidates.
- `QuestionBankTest`: `build` excludes served and retired questions; rebuilt assessment has fresh option order and
  correct index pointing at the stored correct answer; tests and harness round-trip.
- `GenerationJobsTest`: READY first (and skipped when one of its ids was served to the user); BANK next; adoption of
  a running background job of the same level; a background job of another level is cancelled by a user job; a
  background job pauses while grading backlog > 0; READY/BANK jobs do not call `checkAvailable`.
- New `PreGeneratorTest`: no job when disabled, when busy, when LM Studio is down, or when all levels are ready;
  10-minute back-off after a failure (`MutableClock`).

Done when: tests green; by hand: with LM Studio idle, after a few minutes the log shows a pre-generated assessment per
level; starting that level is instant; a second assessment of the same level comes from the bank or a fresh job.

### Risks
- **GPU use while idle**: up to 3 generations after each startup and one after each assessment; the flag turns it
  off.
- Adoption and cancel races: covered by the job lock and tests; review carefully.
- Cancelling a background job mid-request depends on LM Studio stopping on disconnect (see phase 4 risk).
- Opportunity (not in scope): with coding questions in the bank, grading interrupted by a restart could be retried
  (known issue in ARCHITECTURE.md section 10) by storing the bank id on `AnswerEvaluation`.

### ARCHITECTURE.md (after the phase lands)
- Section 3: `BankAssembler`, `PreGenerator`; section 4.2: the four paths; section 9: `assessment.pregenerate.*`;
  section 10: in-memory ready slots, GPU use.
- Decision: **2026-12-15: Assessments come from a ready slot, the bank, or a live job, in that order.** Reasons,
  rules and rejected alternatives as above.

---

## Assumptions made (instead of open questions)

1. One generation runs at a time for the whole app (local, single model); the queue holds 4 more.
2. "Seen" means served at `start`, not answered.
3. Bank questions must have passed the review on their first version; rewritten ones are not banked.
4. A ready (pre-generated) assessment is preferred over a bank-built one; both over a live job.
5. Leaving the assessment page during generation cancels the job (with a confirm); a refresh resumes it.
6. The 5-minute and 1-minute announcements are assertive (they matter for the candidate's timing).
7. Snippet checks never add model calls; a mismatch after the rewrite is fixed by a swap when the true answer is
   among the options, else the generation fails as other rule failures do.
8. Pre-generation is on by default (`assessment.pregenerate.enabled: true`), off in tests.
9. Docker stays off (`code-runner.docker.enabled: false`); Docker is not installed here.
10. The old synchronous `POST /api/assessment?level=` is removed, not kept for compatibility.
