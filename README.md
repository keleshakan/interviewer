# Interviewer

An AI-powered technical assessment platform for Java developers. It generates a fresh assessment for each candidate, matched to their seniority, and grades the answers. The AI is Claude, run through the local Claude Code CLI (`claude`) with your own sign-in; no API key is used. Prompts (including the candidate's written answers) and the model's answers are sent to Anthropic through it, so the data does leave the machine.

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
- **Result details:** once the code review or the design answer is graded, a details button on the result page opens a panel with the question, your answer, and every planted issue or rubric point with its verdict, a note and, for the code review, the line it refers to.
- **Automatic grading:** the AI grades the review against the planted issues and the design against a weighted rubric,
  marking each item covered, partly covered or missed. After grading, the result page shows every expected item with a
  note, and the review code or design scenario again.
- **Learn from Mistakes:** results grouped by topic, weakest topic first (`/learn`).
- **Results history:** `/results` lists your past assessments, newest first, with the points per part. Open one (`/results/<id>`) to see every multiple-choice question with its options, your answer, the correct answer and the explanation, and to open the graded code review and design in the result panel. Results saved before 2026-12-22 did not keep the answer options, so their questions show only your answer and the correct answer. Linked from the dashboard and the top bar.
- **Progress:** `/progress` shows how you are doing over time: points per assessment (total, code review, design), accuracy per topic with a trend word (Improving, Declining, Steady, Not enough data; a trend needs at least 8 answered questions in a topic), and the time spent per section. Charts have a table with the same numbers under "Show data as a table". Linked from the dashboard and the top bar.
- **Practice:** `/practice` lets you answer questions from the question bank at your own pace: choose a level, the topics and 5 to 20 questions. After each answer you see whether it was right, the correct option and the explanation, then a summary with the topics to look at again. Questions you have not seen in an assessment or in practice come first. Nothing is generated and nothing is saved as a result. It needs questions in the bank (Settings -> Generation), is not available while an assessment is running, and limits a user to 30 starts an hour (`practice.max-starts-per-hour`). Linked from the dashboard and the top bar.
- **Review mistakes:** `/review` brings back the multiple-choice questions you got wrong or left unanswered in an assessment, on a schedule (Leitner boxes: due again after 1, 3, 7, 14 and 30 days; a wrong answer sends a question back to box 1). Start a session of up to 20 due questions; you see the correct option and the explanation after each answer, and the box and date the question moved to. The top bar shows how many are due, and the dashboard has a card. Nothing is generated. Only assessments you finish after this feature made it due; older results are not added. Not available while an assessment is running; limits a user to 30 starts an hour (`review.max-starts-per-hour`).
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

Java 21, Spring Boot 4.2, Spring Security, an embedded H2 file database by default (PostgreSQL optional), Vue 3, and Claude through the local Claude Code CLI (`claude-sonnet-5-5` by default).

## Getting started

**Prerequisites:**
- JDK 21. A full JDK is needed: the code snippets of multiple-choice questions are compiled and run to check them.
- A database: nothing to install by default. `spring.profiles.active: h2` in `application.yaml` makes the app use an embedded H2 file database (`./data/interviewer`, see `application-h2.yaml`). PostgreSQL is optional (see Steps).
- Claude Code installed and signed in: the `claude` command is on the PATH (or in `~/.local/bin`), and you ran `claude` once and signed in with `/login`. No API key is needed; any Anthropic key or token in the environment is hidden from the CLI. Set `LLM_COMMAND` (`llm.command`) if the command has another name or path, and `LLM_MODEL` to use another model.
- Generating an assessment runs up to 4 `claude` calls at the same time to finish sooner; set `LLM_MAX_CONCURRENT` (`llm.max-concurrent`) to a lower number, or 1, if you hit rate limits or memory problems.
- Note: assessment prompts, including candidate answers, are sent to Anthropic through Claude Code, and the usage counts against your Claude account or subscription.

**Steps:**
1. Optional, to use PostgreSQL instead of H2: remove the line `spring.profiles.active: h2` from `src/main/resources/application.yaml`, start PostgreSQL on `localhost:5432` and set `spring.datasource.username` and `spring.datasource.password` there (the URL is `jdbc:postgresql://localhost:5432/postgres`). Data in the H2 file is not migrated; PostgreSQL starts empty. PostgreSQL has not been tried with the current version.
2. Run:

   ```powershell
   .\gradlew.bat bootRun
   ```

3. Open <http://localhost:8090> (`server.port`), register (username 3-50 characters: letters, digits, `.`, `_`, `-`; password 8-72 characters), and start an interview.

## Tests

```powershell
.\gradlew.bat test --tests "interviewer.inw.*"
```

## Working with agents

The project has Claude Code subagents in `.claude/agents/`. The flow:

1. `manager-subagent` plans the work and decides where it lives. It does not implement.
2. `backend-subagent` (Java, Spring, `application.yaml`, `build.gradle`) and `frontend-subagent` (`src/main/resources/static`) build it.
3. `content-subagent` owns the quality of prompts, topic guides, question kinds, rubrics and level calibration.
4. `qa-subagent` writes tests, runs the suite and hunts regressions; `security-subagent` reviews and reports (read-only). Neither fixes production code.
5. `docs-subagent` closes the phase: it brings `docs/` and this README in line with the code.

## Note

Candidates no longer submit code that is run. The model's own multiple-choice snippets are screened for dangerous APIs (processes, files, network, reflection, System.exit) before they are run in a separate JVM with time, memory, stack and CPU limits. For real isolation, install Docker and set `code-runner.docker.enabled: true` (no network, read-only file system, memory and process limits).
