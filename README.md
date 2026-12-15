# Interviewer

An AI-powered technical assessment platform for Java developers. It generates a fresh assessment for each candidate, matched to their seniority, and grades the answers. The AI model runs locally through [LM Studio](https://lmstudio.ai/), so no data leaves the machine.

## Features

- **Three levels:** Junior, Mid-Level and Senior, each with its own difficulty.
- **Each assessment has:**
  - 10 multiple-choice questions: 70% direct (3 code-snippet and 4 concept questions) and 30% narrative (3 story
    questions), each of a different kind (predict the output, trace a value, compile or run outcome, API behaviour,
    core fact, next step, estimate a number, review a change, ...; at most one code question asks for a bug or a fix).
    Every wrong answer is a near miss built from a common mistake. The server and the AI check each question (blind
    solve, off-topic or easy-to-guess answers) and rewrite the ones they flag (`assessment.review.enabled`). Stories
    use invented company names; a real company or app (Spotify, Netflix, ...) the model still writes is replaced;
  - 2 LeetCode-style coding questions (Easy, Medium or Medium-hard by level), each built on a different algorithm
    pattern: you implement one method of `class Solution`.
- **40 minutes:** 10 for the multiple-choice questions and 15 for each coding question.
- **Stay on the page:** leaving the assessment (another tab, window or application) gives one warning; leaving a
  second time submits and finishes it with the answers given so far.
- **Points out of 100:** 4 per correct multiple-choice question (40) and up to 30 per coding question.
- **Automatic grading:** coding answers are run against hidden tests and reviewed by the AI.
- **Learn from Mistakes:** results grouped by topic, weakest topic first.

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

Candidate code runs on the local machine with time and memory limits, but without file or network isolation. Run it in a container before using the app with external candidates.
