# Interviewer

An AI-powered technical assessment platform for Java developers. It generates a fresh assessment for each candidate, matched to their seniority, and grades the answers. The AI is Claude, called through the [Anthropic API](https://docs.anthropic.com/). Prompts (including the candidate's code answers) and the model's answers are sent to Anthropic, so the data does leave the machine.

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
  - 2 LeetCode-style coding questions (Easy, Medium or Medium-hard by level), each built on a different algorithm
    pattern: you implement one method of `class Solution`.
- **Live progress while the assessment is prepared** (writing, checking, reviewing, coding questions), with elapsed
  time and a Cancel button. The app checks that the claude command is available before it starts.
- **60 minutes:** 20 for the multiple-choice questions and 20 for each coding question.
- **Stay on the page (currently off):** the page can detect leaving the assessment (another tab, window or application):
  one warning, then a second leave submits and finishes it. This is switched off for testing (`LEAVE_DETECTION_ENABLED` in
  `AssessmentComponent.js`).
- **Points out of 100:** 4 per correct multiple-choice question (40) and up to 30 per coding question.
- **Automatic grading:** coding answers are run against hidden tests and reviewed by the AI.
- **Solution panel:** after a coding answer is graded, a "View solution" button on the result page shows the problem, your code and a model-written reference solution (one of many valid approaches).
- **Learn from Mistakes:** results grouped by topic, weakest topic first.
- **Topics (14):** Java Language, Collections, Data Structures & Algorithms, Web & REST APIs, Exceptions, Concurrency, JVM & Performance, Testing, Databases & SQL, Spring & Hibernate, System Design, Security, Messaging & Distributed Systems and Build & DevOps. The last four have no code-snippet questions (multiple choice only); coding questions are not tied to a topic.
- **Question bank:** Settings -> Generation starts a background generator that writes and checks questions and stores
  them in the database. It stops at 90% of your Claude usage, at a target you set, or when you press Stop, and shows
  what is in the bank. Tune it with `bank.generation.*` and `llm.usage.*` in `application.yaml`.
- **Assessments from the bank:** assessments are built from the question bank when it holds enough checked questions the
  candidate has not seen, so they start at once; when it holds only some groups (story, code, concept or coding
  questions), those come from the bank and only the missing groups are generated; otherwise everything is generated
  live as before (`assessment.use-bank`;
  `assessment.bank.max-seen` limits repeated questions).
- **Keyboard friendly:** A–D or 1–4 choose an answer and Enter goes on; the code editor keeps indentation and closes
  brackets; Esc then Tab leaves the editor.

## Tech stack

Java 21, Spring Boot 4.2, Spring Security, PostgreSQL, Vue 3, and Claude through the local Claude Code CLI (`claude-sonnet-5-5` by default).

## Getting started

**Prerequisites:**
- JDK 21. A full JDK is needed, because coding answers are compiled.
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

Candidate code is screened for dangerous APIs (processes, files, network, reflection, System.exit) and runs in a separate JVM with time, memory, stack and CPU limits. For real isolation, install Docker and set `code-runner.docker.enabled: true` (no network, read-only file system, memory and process limits).
