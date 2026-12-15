# Interviewer

An AI-powered technical assessment platform for Java developers. It generates a fresh assessment for each candidate, matched to their seniority, and grades the answers. The AI model runs locally through [LM Studio](https://lmstudio.ai/), so no data leaves the machine.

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
  time and a Cancel button. The app checks that LM Studio is running before it starts.
- **40 minutes:** 10 for the multiple-choice questions and 15 for each coding question.
- **Stay on the page:** leaving the assessment (another tab, window or application) gives one warning; leaving a
  second time submits and finishes it with the answers given so far.
- **Points out of 100:** 4 per correct multiple-choice question (40) and up to 30 per coding question.
- **Automatic grading:** coding answers are run against hidden tests and reviewed by the AI.
- **Learn from Mistakes:** results grouped by topic, weakest topic first.
- **Keyboard friendly:** A–D or 1–4 choose an answer and Enter goes on; the code editor keeps indentation and closes
  brackets; Esc then Tab leaves the editor.

## Tech stack

Java 21, Spring Boot 4.2, Spring Security, PostgreSQL, Vue 3, and LM Studio running `qwen2.5-coder-7b-instruct`.

## Getting started

**Prerequisites:**
- JDK 21. A full JDK is needed, because coding answers are compiled.
- PostgreSQL.
- LM Studio with `qwen2.5-coder-7b-instruct` loaded and its local server started.

**Steps:**
1. Set the database connection and the LM Studio URL in `src/main/resources/application.yaml`.
2. Run:

   ```powershell
   .\gradlew.bat bootRun
   ```

3. Open <http://localhost:8080>, register, and start an interview.

## Tests

```powershell
.\gradlew.bat test --tests "interviewer.inw.assessment.*" --tests "interviewer.inw.grading.*" --tests "interviewer.inw.llm.*"
```

## Note

Candidate code is screened for dangerous APIs (processes, files, network, reflection, System.exit) and runs in a separate JVM with time, memory, stack and CPU limits. For real isolation, install Docker and set `code-runner.docker.enabled: true` (no network, read-only file system, memory and process limits).
