# Interviewer

An AI-powered technical assessment platform for Java developers. It generates a fresh assessment for each candidate, matched to their seniority, and grades the answers. The AI model runs locally through [LM Studio](https://lmstudio.ai/), so no data leaves the machine.

## Features

- **Three levels:** Junior, Mid-Level and Senior, each with its own difficulty.
- **Each assessment has:**
  - 10 multiple-choice questions: story questions, code-snippet questions and concept questions. Every wrong answer
    comes from a common mistake, which is shown after submitting ("why not this answer"). The AI checks each question
    by solving it blind and rewrites the ones it flags (`assessment.review.enabled`);
  - 2 LeetCode-style coding questions (Easy, Medium or Medium-hard by level), each built on a different algorithm
    pattern: you implement one method of `class Solution`.
- **40 minutes:** 10 for the multiple-choice questions and 15 for each coding question.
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
