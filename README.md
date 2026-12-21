# Interviewer

An AI-powered technical assessment platform for Java developers. It generates a fresh assessment for each candidate, matched to their seniority, and grades the answers. The AI is Claude, called through the [Anthropic API](https://docs.anthropic.com/). Prompts (including the candidate's written answers) and the model's answers are sent to Anthropic, so the data does leave the machine.

## Features

- **Three levels:** Junior, Mid-Level and Senior, each with its own difficulty.
- **Each assessment has:**
  - 10 multiple-choice questions: 70% direct (3 code-snippet and 4 concept questions) and 30% narrative (3 story
    questions), each of a different kind (predict the output, trace a value, compile or run outcome, API behaviour,
    core fact, next step, estimate a number, review a change, ...; at most one code question asks for a bug or a fix).
    Every wrong answer is a near miss built from a common mistake. The server and the AI check each question (blind
    solve, off-topic or easy-to-guess answers) and rewrite the ones they flag (`assessment.review.enabled`). Answers
    to code questions that predict output, a value or a compile/run outcome are checked by actually running the code.
    Stories
    use invented company names; a real company or app (Spotify, Netflix, ...) the model still writes is replaced;
  - 1 code review: a realistic piece of Java code with 3, 4 or 5 planted issues (by level: bugs, security,
    performance, concurrency, design); you write what you would point out in the review and how to fix it.
  - 1 architecture design question: a scenario with requirements; you describe the design, its trade-offs and how it
    copes with failure. Both are answered in free text.
- **Live progress while the assessment is prepared** (writing, checking, reviewing, the review and design questions), with elapsed
  time and a Cancel button. The app checks that the claude command is available before it starts.
- **Time limits:** 20 minutes for the multiple-choice questions; code review and design 15 + 15 (Junior), 20 + 20
  (Mid-Level) or 20 + 25 (Senior). `assessment.time-scale` shortens them for testing, and Settings can turn timing off.
- **Stay on the page (currently off):** the page can detect leaving the assessment (another tab, window or application):
  one warning, then a second leave submits and finishes it. This is switched off for testing (`LEAVE_DETECTION_ENABLED` in
  `AssessmentComponent.js`).
- **Points out of 100:** 4 per correct multiple-choice question (40) and up to 30 each for the code review and the design.
- **Automatic grading:** the AI grades the review against the planted issues and the design against a weighted rubric,
  marking each item covered, partly covered or missed. After grading, the result page shows every expected item with a
  note, and the review code or design scenario again.
- **Learn from Mistakes:** results grouped by topic, weakest topic first.
- **Topics (14):** Java Language, Collections, Data Structures & Algorithms, Web & REST APIs, Exceptions, Concurrency, JVM & Performance, Testing, Databases & SQL, Spring & Hibernate, System Design, Security, Messaging & Distributed Systems and Build & DevOps. The last four have no code-snippet questions (multiple choice only); the review and design questions are not tied to a topic.
- **Question bank:** Settings -> Generation starts a background generator that writes and checks questions and stores
  them in the database. It stops at 90% of your Claude usage, at a target you set, or when you press Stop, and shows
  what is in the bank. Tune it with `bank.generation.*` and `llm.usage.*` in `application.yaml`.
- **Assessments from the bank:** assessments are built from the question bank when it holds enough checked questions the
  candidate has not seen, so they start at once; the code review and design questions are always written live (the bank holds
  multiple-choice questions only; the old coding questions were retired, not deleted). When the bank holds only some
  multiple-choice groups (story, code or concept), those come from it and the rest is generated; otherwise everything
  is generated live (`assessment.use-bank`;
  `assessment.bank.max-seen` limits repeated questions).
- **Keyboard friendly:** A–D or 1–4 choose an answer and Enter goes on.

## Tech stack

Java 21, Spring Boot 4.2, Spring Security, PostgreSQL, Vue 3, and Claude through the local Claude Code CLI (`claude-sonnet-5-5` by default).

## Getting started

**Prerequisites:**
- JDK 21. A full JDK is needed: the code snippets of multiple-choice questions are compiled and run to check them.
- PostgreSQL.
- Claude Code installed and signed in: the `claude` command is on the PATH (or in `~/.local/bin`), and you ran `claude` once and signed in with `/login`. No API key is needed; any Anthropic key or token in the environment is hidden from the CLI. Set `LLM_COMMAND` (`llm.command`) if the command has another name or path, and `LLM_MODEL` to use another model.
- Generating an assessment runs up to 4 `claude` calls at the same time to finish sooner; set `LLM_MAX_CONCURRENT` (`llm.max-concurrent`) to a lower number, or 1, if you hit rate limits or memory problems.
- Note: assessment prompts, including candidate answers, are sent to Anthropic through Claude Code, and the usage counts against your Claude account or subscription.

**Steps:**
1. Set the database connection in `src/main/resources/application.yaml`.
2. Run:

   ```powershell
   .\gradlew.bat bootRun
   ```

3. Open <http://localhost:8090>, register, and start an interview.

## Tests

```powershell
.\gradlew.bat test --tests "interviewer.inw.assessment.*" --tests "interviewer.inw.grading.*" --tests "interviewer.inw.llm.*"
```

## Note

Candidates no longer submit code that is run. The model's own multiple-choice snippets are screened for dangerous APIs (processes, files, network, reflection, System.exit) before they are run in a separate JVM with time, memory, stack and CPU limits. For real isolation, install Docker and set `code-runner.docker.enabled: true` (no network, read-only file system, memory and process limits).
