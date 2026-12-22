# Interviewer: Architecture

Status: first version, 2026-12-11. Based on the working tree at that date (including uncommitted changes on
`master`). Owned by manager-subagent; update it with every structural change and append to the Decisions log.

## 1. Purpose and overview

Interviewer is an AI-powered assessment platform for Java developers. A signed-in user picks a seniority level
(junior, mid, senior) and gets a freshly generated assessment: 10 multiple-choice questions, a code review and an
architecture design question (both answered in free text; since 2026-12-21, replacing the two coding questions). The
three parts are timed separately and taken in order. Multiple-choice answers are scored immediately on submit; the
review and the design are graded by the model, item by item, in the background while the page polls. Results are stored per user and summarised by topic on the "Learn from Mistakes" page. All AI work runs on a
Claude through the local Claude Code CLI (`claude -p`, signed in as the user, no API key). Prompts and answers (including candidates' written answers) are still sent to Anthropic and count against the user's Claude account.

## 2. Tech stack and runtime pieces

| Piece | Technology | Notes |
|---|---|---|
| Backend | Java 21, Spring Boot 4.2 (web, security, data JPA, validation), Gradle (`build.gradle`) | One process, port 8090 (`server.port` in application.yaml). Must run on a **JDK** (not a JRE): `CodeRunner` compiles the multiple-choice snippets it checks. |
| Database (production) | PostgreSQL, `jdbc:postgresql://localhost:5432/postgres` | Configured in `application.yaml`. |
| Database (temporary) | Embedded H2, file `./data/interviewer`, PostgreSQL mode | `h2` profile, `application-h2.yaml`; active by default right now. `data/` is git-ignored. |
| LLM | Claude Code CLI in headless mode (`llm.command`, default `claude`, env `LLM_COMMAND`), model `claude-sonnet-5-5` (env `LLM_MODEL`), the user's own `claude` sign-in, no API key | Called only through `LlmClient`, which starts the process via `CommandRunner` / `ProcessCommandRunner`. Usage counts against the user's Claude subscription limit. |
| Frontend | Vue 3 + Vue Router 4 from unpkg CDN, no build step | Static files in `src/main/resources/static/`, served by Spring Boot. |

```
Browser (Vue SPA) --HTTP JSON + JSESSIONID cookie--> Spring Boot app --JPA--> PostgreSQL / H2
                                                         |
                                                         +--child process `claude -p`--> Claude Code CLI --HTTPS--> Anthropic (Claude)
                                                         +--child JVMs--> candidate / reference Java code
```

## 3. Backend packages

All under `src/main/java/interviewer/inw/`, organised by feature. `InterviewerApplication` is the entry point and
defines the `Clock` bean (`Clock.systemUTC()`).

| Package | Owns | Main classes |
|---|---|---|
| `assessment` | Generating an assessment, levels, timed sections, the assessment API | `AssessmentController` (start, advance, submit, time limits; holds `StoredAssessment` in the session), `GenerationJobs` (background generation: one thread, queue of 4, jobs in memory, expiry 30 min after finishing), `GenerationJob` (one job's state, synchronized), `GenerationController` (`/api/assessment/generation`; the session holds only the job id `generationJob`; passes the signed-in username to `GenerationJobs.start`), `QuestionSource` (interface implemented by `bank.BankQuestionSource`: `pickFull` (always empty while review and design are not stored in the bank), `pickGroups`, `markServed`; `QuestionSource.NONE`), `QuestionRef`, `BankPick` (the bank-built assessment, its refs and how many were served before; server-side only), `GenerationStatus` (what the page polls), `GenerationStage` (the five stages and their labels), `GenerationProgress` (stage callback), `GenerationCancelledException`, `GenerationParts` (package-private: runs the parallel model calls of one generation on daemon threads, fail fast, `close()` interrupts unfinished parts), `AssessmentGenerator` (prompts, validation, option shuffling, the code review and design calls), `AssessmentSchema` (JSON schemas for the multiple-choice, code review, design and blind-review calls, question counts, fixed `TOPICS`: 14 names, listed in the 2026-12-20 decision), `TopicGuides` (short "cover" text for the three newest topics, added to story and concept plan lines), `QuestionKinds` (the kinds of questions and their instructions), `MultipleChoiceChecks` (rule checks of a question), `SnippetProgram` (turns a code question's snippet into a runnable program, reads what an answer claims; pure), `SnippetVerifier` (runs the snippet through `CodeRunner` and gives a MATCH / MISMATCH / SKIPPED verdict on the answer key), `QuestionReviewer` (blind review by the model), `QuestionPlan` (random topics, kinds, story settings, a setting and company for the review and for the design), `CodeThemes` (per-level code-snippet themes), `GeneratedAssessment` (server-side model incl. secrets: planted issues and rubric), `Seniority` (levels, production time limits, prompt guidance, planted-issue count), `Section` (mc / review / design), `TimeLimits` (applies `assessment.time-scale`), `AssessmentGenerationException` |
| `grading` | Grading the review and design answers, running the model's snippets, polling endpoint | `GradingService` (single-thread background executor; grades each answer against its items in one model call), `GradedItem` (one planted issue or rubric point with its verdict), `CodeRunner` (compile locally with `--release 21`, then run each input through a `Sandbox`), `Sandbox` (package-private: how a run starts) with `LocalSandbox` (child JVM with limits) and `DockerSandbox` (throw-away container, optional), `SourceGuard` (static screen of the model's snippets for blocked APIs), `GradingScores` (score formula: weighted coverage), `EvaluationView` (what the browser sees), `ReviewView` / `ReviewViews` (the result panel's data, built from the stored question, grading and answer; pure) and `ReviewNotReadyException`, `GradingController`, `GradingCleanup` (marks interrupted grading FAILED at startup) |
| `learning` | Persisted results and the "Learn from Mistakes" overview | Entities `AssessmentResult`, `QuestionAttempt`, `AnswerEvaluation`; repositories `AssessmentResultRepository`, `QuestionAttemptRepository`, `AnswerEvaluationRepository`; `LearningService`, `LearningController`, `LearningOverview`; `ResultSummary` and `ResultDetail` (results history, 4.5a; points per part, and the saved questions with their options and answer key); `Trends` (pure, package-private) and `TrendsView` (progress page, 4.5b); spaced repetition (step 2d, 4.8): entity `ReviewItem` (table `review_items`) with `ReviewItemRepository`, `ReviewScheduler` (writes items after a submit and after a review answer, each write in its own `REQUIRES_NEW` transaction; builds the summary), `Leitner` (pure: the five boxes and their gaps), `QuestionFingerprint` (pure: the hash that says two questions are the same one) and `ReviewSummary` (due, total, next due, per box); `SectionSeconds`, `FocusLoss`, `AssessmentPoints` (points out of 100), `GradedQuestion`, enums `AnswerType`, `GradingStatus` |
| `llm` | The only way to call the model | `LlmClient` (`Prompt` record, up to `llm.max-concurrent` requests at once in fair FIFO order, per-call timeout scaled by output tokens, JSON-schema output), `JsonSchemas` (schema builder helpers), `LlmException` (message is safe to show users) |
| `bank` | The question bank (phase A of `docs/question-bank-plan.md`; the generator job follows in phase C) | Entity `BankMultipleChoice` (table `bank_mc_questions`; the old `bank_coding_questions` table is kept but no longer mapped, its rows retired by `CodingQuestionsRetirement` at startup), repository, `QuestionBank` (saves per item in its own transaction, de-duplicates by `ContentHash` and `NearDuplicates`, counts, `stats()`), `JsonColumns`, `McItem`, `SaveResult`, `BankCounts`, `BankStats`, `BankController` (`GET /api/bank/stats`, counts only); serving side (2026-12-20): `BankServing` + `BankServingRepository` (table `bank_servings`), `McRef` (light projection), `BankAssembler` (pure selection), `BankQuestionSource` (reads, maps rows to candidate questions, records servings); practice side (2026-12-22): `PracticeBank` (picks and maps questions, records answered ones as servings of type `MCP`), `PracticeSelection` (pure choice of ids), `PracticeQuestion` (server-side record with the key; never serialized). `bank` implements an interface of `assessment`; `assessment` never imports `bank` |
| `practice` | Practice mode (step 2c) and review sessions (step 2d): quiz sessions, no model call | `PracticeController` (`/api/practice/start`, `/api/practice/answer`; keeps one `QuizSession` in the HTTP session under `quizSession`; answers 409 while an assessment is running), `PracticeService` (validates level, topics and count, then counts the per-user start, builds the session, checks answers), `ReviewController` (`/api/review/summary`, `/start`, `/answer`; uses the same `quizSession` attribute, so a review start replaces a practice session and the other way round), `ReviewSessionService` (rebuilds due questions from the attempt snapshots, checks answers and moves the item in the schedule), `StartLimiter` (rolling-hour start counter in memory; practice and review each own an instance), `QuizSession` (server side: user, source `PRACTICE` or `REVIEW`, items with the correct index and explanation, answered flags; `synchronized` record of the first answer, a repeat gets the stored result), `QuizView` (what the browser gets: questions without key; also `QuizAnswerResult` and, for review, `ReviewAnswerResult`), `PracticeException` (status, optional `code`, message). `practice` uses `bank.PracticeBank` and `assessment` (`AssessmentSchema.TOPICS`, `Seniority`, `AssessmentController.SESSION_KEY`; the schema class and the key are now public) |
| `user` | Users and registration | `User` entity, `UserRepository`, `UserService` (also the `UserDetailsService`) |
| `config` | Security | `SecurityConfig` (BCrypt, `AuthenticationManager`, filter chain, CORS) |
| `controller` | Auth API and SPA forwarding | `AuthController`, `SpaController` (forwards the page URLs, including `/results/**`, `/progress`, `/practice`, `/review`) |

Dependency direction: `assessment` uses `grading` (`CodeRunner`, `GradingService`), `learning` and `llm`;
`grading` uses `learning` (entities, repositories) and `llm`; `learning` uses `assessment` types
(`GeneratedAssessment`, `Seniority`) and `user`. `assessment` and `learning` therefore depend on each other (see
section 12).

## 4. Main flows

### 4.1 Sign-in

1. `POST /api/auth/register` with `{username, password, confirmPassword}`. `AuthController.RegistrationRequest`
   validates: username 3-50 characters of letters, digits, `.`, `_`, `-`; password 8-72 characters and at most 72
   bytes in UTF-8 (the BCrypt limit, checked separately because a non-ASCII password can pass the character limit);
   the two passwords must match. A failure answers 400 `{"success": false, "message": ...}` (the controller's own
   `@ExceptionHandler` keeps this shape and reports the first violation in a fixed order). `UserService.register`
   then checks the name is free (400 with the same body when taken) and stores a BCrypt hash. Role is always `USER`.
2. `POST /api/auth/login` with `{username, password}`. `AuthController` calls the `AuthenticationManager`
   (backed by `UserService`), then saves the `SecurityContext` into the HTTP session explicitly with
   `HttpSessionSecurityContextRepository`. A blank username or an empty password answers 401 without calling the
   `AuthenticationManager`; wrong credentials answer 401 `{"success": false, "message": "Invalid username or password"}`.
   If a session already exists, login first removes every attribute of it (assessment, generation job, focus log) and
   then calls `changeSessionId()`, so a planted session id is worthless and the next user on a shared browser does not
   inherit the previous one's assessment. The browser keeps the `JSESSIONID` cookie.
3. `LoginComponent` stores `authenticated=true` and `username` in `localStorage`. The router guard in `index.html`
   uses only this flag; the server is the real check.
4. Any API call that returns 401 (`HttpStatusEntryPoint`) makes the page clear `localStorage` and go to `/login`.
5. `POST /api/auth/logout` invalidates the session.

### 4.2 Generating an assessment

1. `SeniorityComponent` shows the levels and their time limits (`GET /api/assessment/time-limits`) and routes to
   `/interview/assessment?level=...`.
2. `AssessmentComponent` starts a job with `POST /api/assessment/generation?level=...`. The server first checks
   the Claude CLI (`LlmClient.checkAvailable`: runs `claude --version` only, no model call, remembered after success;
   502 when the command is missing or does not start), then queues the job on `GenerationJobs`'
   single thread (202; 200 when the session's job of the same level is resumed; 409 with `level` when a QUEUED or
   RUNNING job of another level exists; 503 when 1 running + 4 waiting). The page polls
   `GET /api/assessment/generation` every 2 s (`GenerationStatus`: status, stages, current stage label, seconds since
   creation, `typicalSeconds` = mean run time of the last 5 successful jobs of the level without queue time, queue
   position, `modelBusy` while grading is queued or running, failure message) and can cancel with `DELETE` (a queued
   job is removed; a running one is interrupted and stays `CANCELLED` until it expires). On `DONE` the page calls
   `POST /api/assessment/start`.
   Before queueing (and before the Claude check), `GenerationJobs.start` asks `QuestionSource.pickFull` on the request
   thread (database reads only) when `assessment.use-bank` is on. Since 2026-12-21 the bank holds no review or design
   questions, so `pickFull` always answers empty and this instant path is dormant (kept for step 2, when they are
   stored). When it supplies a whole assessment (`BankAssembler`: 3 story / 3 code / 4 concept, ten different topics,
   kinds different per group, at most one "what is wrong" per group, no retired ones; two passes: only
   questions this user was not served, then up to `assessment.bank.max-seen` served ones, least used first, random among
   equals; 20,000-step budget), the job is created already `DONE` with `source: BANK`, all stages skipped, never enters
   the executor or `backlog()`, is not counted in `typicalSeconds`, and the POST answers 202. Options are shuffled again
   and `correctOptionIndex` recomputed; order is `GeneratedAssessment.interleave` (same as live). Any bank failure logs a
   WARN and the live path runs. `claim` (the candidate presses Start) records `bank_servings` rows and bumps
   `times_used`/`last_used_at` outside the `GenerationJobs` monitor; a discarded job burns nothing. Hybrid by group: when the
   whole assessment is not possible, the queued job (`AssessmentBuilder`, on the job thread) asks
   `QuestionSource.pickGroups` for whole multiple-choice groups (story, code, concept; `AssessmentPart`, whose
   REVIEW and DESIGN the bank never supplies) from the bank: the biggest feasible set first, then the one saving the
   most waiting, each set within
   `max-seen` and only if the groups left over can be planned around its topics (`QuestionPlan.canPlan`). The live groups
   get a plan without those topics (`QuestionPlan.random(..., reservedTopics, live)`) and `generateParts` writes, checks,
   reviews and rewrites only them; stages not needed stay `skipped`. The groups are merged with `interleave` (same order as
   live), the job's source is `MIXED` (set as soon as the groups are known), stored questions are marked served at `claim`
   only. Such a job still passes `checkAvailable` and the queue (it generates something), counts in `backlog()`, and is
   not counted in `typicalSeconds`. Nothing usable or any bank/plan failure: plain `generate`, source `GENERATED`.
3. `AssessmentGenerator.generate(level, progress)` runs on the job thread and reports each stage
   (`WRITING_QUESTIONS`, `CHECKING_QUESTIONS`, `REVIEWING` if enabled, `REWRITING` if called,
   `WRITING_OPEN_QUESTIONS`); a stage not reached is `skipped`. After a cancel the next report throws
   `GenerationCancelledException`, and the interrupt ends a waiting or running model call; the catches around the
   review and the rewrite let a cancel or an interrupt through. `LlmException` (including
   `AssessmentGenerationException`) makes the job `FAILED` with its message; anything else `FAILED` with a generic one.
   - `QuestionPlan.random` picks a distinct topic per question (from `AssessmentSchema.TOPICS`), question kinds,
     code themes (`CodeThemes.forLevel`), story setting/role/opening, and a product setting and invented company for the code review and
     for the design (`OpenQuestion`, different from the stories').
   - Writing (stage `WRITING_QUESTIONS`): five calls at the same time on `GenerationParts` workers, submitted in the
     order code review, design, stories, code, concepts. The multiple-choice questions come from three calls, one per group
     (`multiple_choice_stories` 3 questions, max 7000 output tokens; `multiple_choice_code` 3, max 6400;
     `multiple_choice_concepts` 4, max 5000: `groupTokens` = 1000 + 2000 / 1800 / 1000 per question). Each uses the
     shared prompt, plan text and `AssessmentSchema.multipleChoice` builders with the other groups' counts at 0, so it
     sees only its own plan lines. The job thread waits for the three (any part's failure, review and design included,
     ends the wait at once) and merges them in fixed group order, never completion order. Together 3 story, 3 code and
     4 concept questions (30% narrative, 70% direct). Each question's fields come in this order: `question`, `answerFormat` (what all four
     answers are), `explanation` (the answer worked out first), `correctAnswer`, then 3 `wrongAnswers` as
     `{mistake, answer}`: each wrong answer is a near miss built from a concrete misconception, so it is about the
     question and cannot be ruled out just for being off-topic.
   - Checks: `MultipleChoiceChecks` (3 distinct non-empty wrong answers, no "all/none of the above", no letters or
     positions, no correct answer that gives itself away by length, code present) and its soft problems, which only
     cost a rewrite: a question that asks what is wrong against its kind, and (except code questions) one whose
     correct answer uses the question's words while at least two wrong answers share no word with the question or
     the correct answer. Run check (always on, no model call): for code questions whose *planned* kind is
     predict the output, trace a value or compile or run outcome, `SnippetVerifier` builds a program
     (`SnippetProgram.build`: screened by `SourceGuard`; SQL, non-`java.` imports, library annotations, or a type or
     method without `main` give no program; statements are wrapped in a `Main`), skips nondeterministic snippets
     (threads, randomness, time, `Set.of`/`Map.of`, `assert`, `args`) and hedged keys, runs it twice and compares
     the result with the key and the wrong answers. Only strong evidence gives MISMATCH: compile errors that our
     wrapping can cause, "it compiles" for wrapped statements, a superclass of the thrown exception, descriptive
     answers and, for trace a value, a printed value the question does not name are all SKIPPED. A MISMATCH is a
     rule problem: rewritten first, and a rewrite must pass the run check too. If it still mismatches, a wrong
     answer that equals the real result is swapped in as the key (explanation "Running this code prints: X.");
     otherwise `AssessmentGenerationException`. Cost about 2 s per snippet. Then, if `assessment.review.enabled`, `QuestionReviewer` makes one call (temperature 0)
     in which the model solves all 10 blind and names unrelated options, easy-to-guess (`giveaway`) and ambiguous
     questions. Up to `MAX_REWRITES` = 4 questions (rule
     failures first) are rewritten in one more call, with their plan entries and problems; a new version is used
     only if it passes the checks. A failed review or rewrite keeps the questions; a question that still breaks a
     rule throws `AssessmentGenerationException`. Flags and rewrites are logged at INFO.
   - Questions are interleaved (`mixQuestions`) and options shuffled; the correct index is recorded server-side.
     The mistakes only steer the model; they are not shown.
   - The code review call (`code_review_question`, `AssessmentSchema.codeReview(n)`, max 6000 tokens) writes a
     realistic Java class or service of about 40-120 lines (at most `MAX_REVIEW_CODE` = 7000 characters) with exactly
     `Seniority.codeReviewIssues()` planted issues (3 / 4 / 5 by level), each `{category, location, description, fix}`;
     categories are `AssessmentSchema.ISSUE_CATEGORIES` (an unknown one becomes BUG). The issues come before the code in
     the schema so the model plans them first. `toCodeReview` drops an issue whose `location` (a method or field name)
     does not occur in the code and fails the question below `MIN_REVIEW_ISSUES` = 2. The design call
     (`design_question`, `AssessmentSchema.design()`, max 3000 tokens) writes a scenario, 3-6 requirements and a rubric
     of 5-8 points with weights 1-3. Both run on their own workers beside the multiple-choice path; the job thread
     reports `WRITING_OPEN_QUESTIONS` at the end, after the multiple-choice path, while it waits for them. Only the job
     thread reports stages. When the job ends for any reason (success, failure, cancel), `GenerationParts.close()`
     interrupts every unfinished part, which kills its `claude` process.
   - The planted issues and the rubric are the hidden answer key: they stay on the server until the answer is graded.
4. `POST /api/assessment/start` claims the `DONE` job's result once (404 without a job; 409 while not ready, with the
   failure message, or when cancelled), removes `generationJob` from the session and stores a `StoredAssessment` (id, level, limits, full `GeneratedAssessment`, current section,
   section start) in the HTTP session under `currentAssessment` and returns an `AssessmentView` without correct
   answers, explanations, planted issues or rubric. The clock starts only now, at `start`, not when the job finished.
5. LLM failures surface as 502 with `{"message": ...}` (`@ExceptionHandler(LlmException.class)`).

### 4.3 Timed sections: create, advance, submit

Sections run in a fixed order: `mc` -> `review` (code review) -> `design`. Only the current section is open; a finished one
cannot be reopened.

| Step | Request | Server behaviour |
|---|---|---|
| Start | `POST /api/assessment/start` (after a generation job is `DONE`) | Section `mc` starts at `clock.instant()`. Response includes `timing`. |
| Advance | `POST /api/assessment/advance` `{assessmentId, section, multipleChoiceAnswers, reviewAnswer}` | `section` must equal the current one (else 409). Stores that section's answers as final, records seconds used, starts the next section's clock. `design` cannot be advanced (409). |
| Submit | `POST /api/assessment/submit` `{assessmentId, designAnswer}` | Only in section `design` (else 409). Scores multiple choice, saves the result, removes the session entry, starts background grading. |
| Focus | `POST /api/assessment/focus` `{assessmentId, state}` | Sent by the page each time the candidate leaves it (`left`: another tab, window or application) and comes back (`back`). The server counts leaves and measures time away; kept in its own session attribute `assessmentFocus`. The second leave (`MAX_LEAVES`) ends the assessment: the page sends its answers to `POST /api/assessment/end`. |
| Check in | `GET /api/assessment/timing?assessmentId=` | Every 5 minutes during a section. Returns the current `timing` and changes nothing. Keeps the session alive and corrects the countdown. 409 if the assessment is gone or replaced. |

Rules, all enforced on the server in `AssessmentController`:

- **Deadline** = section start + that section's limit (`StoredAssessment.deadline()`).
- **Grace period**: `GRACE = 60 s`. Answers arriving up to deadline + 60 s count. The browser submits by itself at
  the deadline; the grace covers network delay and throttled timers in background tabs.
- **Late answers**: after deadline + grace, the section still ends, but its answers are discarded (multiple choice
  becomes all unanswered, a written answer becomes empty) and the response has `late: true`.
- **Time used** per section is capped at the limit (grace does not count) and stored as `SectionSeconds`.
- **Replaced assessments**: a new `POST /api/assessment/start` replaces the session entry; requests
  with an old `assessmentId` get 409.
- **Timing in responses**: `TimingView {section, deadline (epoch ms), serverNow (epoch ms), limits}`. The browser
  computes `clockOffset = serverNow - Date.now()` so a wrong local clock does not change the countdown, ticks every
  second, catches up on `visibilitychange`, and calls advance/submit automatically when time is up.
- **Limits** (minutes, multiple choice / review / design), set in `Seniority`: Junior 20 / 15 / 15, Mid-Level
  20 / 20 / 20, Senior 20 / 20 / 25.
- **`assessment.time-scale`**: `TimeLimits` multiplies the limits in `Seniority` by this factor and rounds to
  whole minutes (minimum 1). It is 1.0; lower it only to keep test runs short. The LLM prompts still size the review
  code and the design for the unscaled time.

### 4.4 Background grading and polling

1. On submit, `LearningService.record` saves an `AssessmentResult` with one `QuestionAttempt` per multiple-choice
   question and two `AnswerEvaluation`s with status `PENDING`: `CODE_REVIEW` and `DESIGN`, each with the answer
   text (empty if none) and its question as JSON in `problem_json` (planted issues or rubric included). Then the
   session entry is removed and `GradingService.gradeInBackground(resultId, assessment)` grades them one after the
   other.
2. `GradingService` uses one daemon thread with a queue of 20. A full queue marks the evaluations `FAILED`.
3. A blank answer scores 0 without a model call ("No review was submitted." / "No design was submitted."). Otherwise
   one call (temperature 0, answer cut at `MAX_ANSWER_CHARS` = 12000) gets the question, its items (each planted
   issue, or each rubric point with its weight) and the answer, and returns exactly one `{note, verdict}` per item
   (`COVERED` / `PARTIAL` / `MISSED`) and overall feedback. The prompt tells the model to treat the answer as data
   and ignore instructions written in it. The answer sits between delimiters with a per-call random token
   (`GradingService.randomToken`: 8 random bytes in hex): `<answer-TOKEN>` and, for the code review, `<code-TOKEN>`.
   `GradingService.neutralize` turns any `<answer` or `<code` tag in the candidate's text into `&lt;answer` /
   `&lt;code` and replaces the token itself with `[removed]`, so the answer cannot close the block and write its own
   instructions. The graded items are stored as JSON in `details_json`.
4. Older results have `CODING` / `SECOND_CODING` (and some `CLASSIC`) evaluations; they are shown with their old
   scores and never graded again.
5. Scores are computed by `GradingScores.open`, never by the model: weighted coverage, a covered item counts its full
   weight and a partial one 0.6 of it (review items weigh 1). Each evaluation ends `DONE` or `FAILED`.
   `AssessmentPoints` turns them into points out of 100: 4 per correct multiple-choice question (40) plus each
   answer's score times 0.3 (30 + 30). A result has a total only once both answers are `DONE`; a `FAILED` one gives
   no total. Older results keep their old weights (two coding answers 30 + 30; a single coding answer 50 with 5 per
   question).
6. The page polls `GET /api/assessment/results/{id}/evaluation` every 5 s for up to 15 min, until both parts are
   `DONE` or `FAILED`. The endpoint returns 404 for unknown ids and for other users' results. The question and the
   graded items (expected fix or rubric point, verdict, note) are in the response only once that part is no longer
   `PENDING`; "See what was expected" on the result page opens them.
7. On startup `GradingCleanup` marks every remaining `PENDING` evaluation `FAILED` (grading lives in memory and a
   restart interrupts it).
8. Once a part is graded (`DONE` or `FAILED`) the result page can open the result panel (`ResultPanel.js`):
   `GET /api/assessment/results/{id}/review/{key}` (`key` `review` or `design`) returns that part's question, the
   candidate's own answer and every planted issue or rubric point with verdict, note, weight, earned share
   (`GradingScores.share`) and, for the code review, the line of the code where the issue's `location` first appears
   (`ReviewViews.line`, a whole-identifier match). It reads only what is already stored on `answer_evaluations`
   (`problem_json`, `details_json`, `answer`), never the session; no new columns. Older rows without a stored question
   give `available: false`. 404 for another user's result, an unknown key or a result without that part, 409 while
   the part is `PENDING`. Plan: `docs/result-panel-plan.md`.

### 4.5 Learn from Mistakes

`GET /api/learning` returns a `LearningOverview` built by `LearningService.overview` from all of the user's
`QuestionAttempt`s (one JPQL query): totals, and per topic the attempts, correct count, percentage and a status
(`STRONG` >= 80 %, `PRACTICE` >= 50 %, else `FOCUS`) with a canned feedback line, weakest topic first, plus a
summary sentence. It deliberately contains no question texts or correct answers. Only multiple-choice questions
count; the review and design grades are not part of it. Used by `LearningComponent` (`/learn`) and the feedback block
of `DashboardComponent`.

### 4.5a Results history

Two reads in `LearningController`, both `Cache-Control: no-store`, both for the signed-in user only:

1. `GET /api/learning/results`: `LearningService.results` reads the ids of the user's newest 100 results
   (`AssessmentResultRepository.findNewestIdsForUser`, `MAX_RESULTS`; ids first, because a limit on a fetch join would
   run in memory), loads those results with their evaluations (`findAllWithEvaluationsByIdIn`), keeps the id order
   (newest first) and maps each to a `ResultSummary` (points per part, `totalPoints` null until graded, `maxPoints`,
   `timeUsed`; no question text). A result with no evaluation rows, or only the unscored `CLASSIC` one, has `parts`
   `[]`, 4 points per question, `maxPoints` = the multiple-choice maximum and `totalPoints` null
   (`AssessmentPoints.hasGradedAnswers`).
2. `GET /api/learning/results/{id}`: `LearningService.result` finds the result and keeps it only if it belongs to the
   caller, so an unknown id and another user's id both answer 404 with no body. The `ResultDetail` is the summary plus
   `questions[]` (`number, topic, scenario, code, question, options, yourAnswer, correctAnswer, correct, explanation`).
   `options` comes from `question_attempts.options_json`; it is null for rows saved before 2026-12-22 and for text that
   is not a JSON array of strings (the parser never throws).
3. The review and design details are not repeated there: the page opens the existing result panel
   (`GET /api/assessment/results/{id}/review/{key}`) and, while a part is `PENDING`, polls
   `GET /api/assessment/results/{id}/evaluation` (4.4).

`LearningService.record` writes `options_json` (all four options in the order shown) for every new attempt. The pages are
`/results` (`ResultsHistoryComponent`, table of past assessments) and `/results/:id` (`ResultDetailComponent`).

### 4.5b Progress (trends)

`GET /api/learning/trends` (`LearningController`, `no-store`, signed-in user only) calls `LearningService.trends`, which
runs three queries that select only the columns needed (no answer, feedback or question text):
`AssessmentResultRepository.findTrendRowsForUser` (oldest first), `findTrendEvaluationsForUser` (type, status, score) and
`QuestionAttemptRepository.findTrendRowsForUser` (result id, topic, correct). The pure, package-private `Trends.build`
turns them into a `TrendsView`:

1. `assessments`: the last 30 results, oldest first. Each point rebuilds a light `AssessmentResult` from the rows so that
   `AssessmentPoints` decides the weights of every generation of assessment in one place. `reviewPoints`,
   `designPoints` and `totalPoints` are null while pending or failed; for results from before the code review and
   design questions they are null too (and so is `totalPoints` for a result without graded rows).
2. `averageSeconds`: mean per section over those 30 points, ignoring null values; null when no point has the value.
3. `topics`: built from the attempts of all of the user's results, not only the last 30. Weakest first (accuracy
   ascending, then attempts descending, then name). `series` is the running accuracy after each assessment that
   contained the topic. A topic with 8 or more attempts gets `recentAccuracy` (last 5 attempts) and `earlierAccuracy`
   (the ones before) and a `trend`: `UP` when recent minus earlier is at least 15 percentage points, `DOWN` at -15 or
   less, else `FLAT`; with fewer than 8 attempts both are null and the trend is `NONE`.

The page is `/progress` (`ProgressComponent`, 7).

### 4.6 Question bank generation

Settings -> Generation starts `BankGenerationService` (`POST /api/bank/generation`): its own daemon thread, one run at a
time, one `claude` process at a time, state in memory only (after a restart: `IDLE`, nothing resumes). The loop:
check Stop and usage; `BankPlanner` picks the emptiest cell (level x STORY/CODE/CONCEPT, relative to 3/3/4
per assessment, within the selected levels and targets); `AssessmentGenerator.generateBatch` writes one group, checks it
(rules, snippet run, blind review of that group, no rewrite) and returns only clean questions;
`QuestionBank` saves them (each item in its own transaction, never inside an outer one) and de-duplicates. Stops:
Stop button (interrupt, the `claude` process is killed, the unsaved batch is dropped), usage >= `usage-threshold` (0.90,
checked between batches), usage >= `hard-stop` (0.95) or a rejected window (the running call is cancelled, the batch
is dropped), a usage-limit error, targets reached, `max-consecutive-failures` failed batches (backoff 30 s doubling to
5 min), sign-in missing. Between stages it waits while `GenerationJobs.backlog()` or `GradingService.backlog()` is above
0, so candidates go first. Without any usage figure Start needs `acknowledgeNoGauge`. The Settings page polls
`GET /api/bank/generation` (3 s while active) and `GET /api/bank/stats`.

### 4.7 Practice mode (step 2c)

Page `/practice` (`PracticeComponent`, 7) reads `GET /api/bank/stats` for the number of questions per level and topic,
then `POST /api/practice/start` `{level, topics, count}`. No model call is made.

1. `PracticeController.start` answers 409 `{message}` when the HTTP session still holds an assessment
   (`AssessmentController.SESSION_KEY`; submit and end remove it).
2. `PracticeService.start` first checks the level (400), `count` (null means 10; 1 to 20, else 400) and `topics`
   (missing or empty means all 14; names matched to `AssessmentSchema.TOPICS` ignoring case; an unknown name or more
   names than topics: 400; duplicates dropped). Only then it counts the start in the user's rolling hour
   (`practice.max-starts-per-hour`, default 30, kept in memory by a `StartLimiter`; over the limit: 429 `{message}`), so
   a bad request does not use a start. A valid start that finds no question (step 4) is still counted.
3. `PracticeBank.pick` loads the light `McRef` rows of the level and topics that are not retired
   (`practiceRefs`) and the user's servings of type `MC` and `MCP` (`servedCounts`). `PracticeSelection.select` orders
   each topic's questions unseen first, then least served first, ties random; the topics then take turns in random
   order until `count` questions are chosen. `BankQuestionSource.toMultipleChoice` shuffles the options.
4. Nothing picked: 401 when the user row cannot be found (`UnknownUserException`), else 409 `{message, code: "EMPTY"}`.
   Fewer than `count` picked: the session is shorter, `shortfall` is true and `message` says how many exist.
5. The server keeps a `QuizSession` (random id, the user's name, source `PRACTICE`, level, items with the bank id, the
   correct index, the explanation and the option count) in the HTTP session and returns a `QuizView`:
   `{sessionId, source, level, requested, served, shortfall, message, questions[{number, topic, scenario, code, question,
   options}]}`. A new start replaces the old session.
6. `POST /api/practice/answer` `{sessionId, number, answer}` (answer = index of the shown option): the session must
   belong to the user and have that id, else 409 "This practice session was replaced..."; an unknown number or an answer
   outside the options: 400; a session of source `REVIEW` is also refused with the "replaced" 409. The first answer of a
   question is recorded under the session's lock (`QuizSession.record`), `PracticeBank.markPracticed` upserts the `MCP`
   serving once (a failure is logged and ignored) and the reply is `{number, correct, correctOptionIndex, explanation,
   answeredCount, totalCount}`. The answer is idempotent: a repeated POST for a question that was answered (for example
   a retry after a lost reply) returns 200 with the first result, ignores the new `answer` and writes nothing again.
   An unreadable body gets 400 "The answer could not be read."; an unreadable start body gets 400 "The request is not
   valid. Check the level, topics and count."

`QuizRunner` shows one question at a time, calls the answer endpoint, shows the explanation and ends with a summary
(score, topics answered wrongly). Nothing about a practice session is saved as a result or an attempt, so it does not
change points, trends or Learn from Mistakes. `BankServing.PRACTICE` ("MCP") is read only by practice, so practising
does not count as "seen" in assessments (they read only `MC`).

### 4.8 Review of mistakes, spaced repetition (step 2d)

Page `/review` (`ReviewComponent`, 7) reads `GET /api/review/summary` and starts a session with `POST /api/review/start`
`{count}`. The navbar link and the dashboard card read the same summary for the number due. No model call is made.

**Writing the schedule.** `LearningService.record` saves a submitted assessment and then registers an `afterCommit`
callback (run at once if no transaction is active). The callback calls `ReviewScheduler.afterRecord(user, saved)`, so a
failure there is only logged (ids and the exception class, never question text) and the saved result is never lost or
rolled back; the items of that submit are then simply missing. For each saved attempt that has an `options_json`
(older attempts never create items):

1. The question's identity is `QuestionFingerprint.of(scenario, code, question)`: SHA-256 of the three texts, lower case
   and with white space collapsed. It is the same formula as the bank's content hash (a test in the bank package
   compares the two).
2. A wrong or unanswered question creates the item `(user, hash)` in box 1, due after 1 day, or, if the item exists,
   sends it back to box 1 and points `attempt_id` at the newest attempt (`times_wrong` + 1).
3. A correct question moves an existing item one box up (`times_correct` + 1); with no item nothing is created.
4. Every write runs in its own `REQUIRES_NEW` transaction. A unique-key clash (`DataIntegrityViolationException`) or an
   optimistic-lock failure (`ObjectOptimisticLockingFailureException`, from the `@Version` column) is retried once in a
   fresh transaction against the row that exists then. A failing attempt does not stop the others.

**The Leitner schedule** (`Leitner`, pure, with the injected `Clock`): five boxes, gaps of 1, 3, 7, 14 and 30 days.

| Box | 1 | 2 | 3 | 4 | 5 |
|---|---|---|---|---|---|
| Days until due after reaching it | 1 | 3 | 7 | 14 | 30 |

A correct answer moves a question one box up (box 5 stays in box 5 and is due after 30 days again); a wrong or
unanswered one goes back to box 1. Nothing is removed, so a learned question comes back every 30 days.

**Starting a session.** `POST /api/review/start` takes an optional body `{count}` (a missing body or null means 10; 1 to
20, else 400).

1. 409 `{message}` when the HTTP session still holds an assessment (as in practice).
2. The count is checked first, then the user is looked up (401 through `UnknownUserException` if gone), then the start
   is counted in a rolling hour (`review.max-starts-per-hour`, default 30; 429), so a bad count does not use a start.
3. `ReviewItemRepository.findDue` reads the user's due items (`due_at <= now`), longest waiting first, at most 40
   (twice the largest count, so a few unusable snapshots do not shorten the session).
4. The snapshots come from `QuestionAttemptRepository.findByIdsForUser` (only the user's own attempts). A question is
   rebuilt from its `options_json` and `correct_answer`; the options are shuffled again. A snapshot that is missing, has
   no option list, does not hold exactly 4 distinct options or does not contain the correct answer is skipped, logged
   by item id, and the item is pushed 365 days ahead (`ReviewScheduler.postponeUnusable`) so it stops counting as due.
   A new miss of the same question brings it back.
5. Nothing usable: 409 `{message, code: "NOTHING_DUE"}`. Fewer than `count`: the session is shorter, `shortfall` is true
   and `message` says how many are due.
6. The server keeps a `QuizSession` of source `REVIEW` (items with the correct index, explanation and the review item
   id) under the shared `quizSession` attribute, so it replaces any practice session, and returns the `QuizView` of
   practice with `level` null and no key.

**Answering.** `POST /api/review/answer` `{sessionId, number, answer}`: the session must be the user's, of source
`REVIEW` and with that id, else 409 "This review session was replaced. Start a new one."; unknown number or an index
outside the options: 400. The first answer of a question is recorded under the session's lock and `ReviewScheduler.
afterReviewAnswer` moves the item: `ReviewItem.reviewed` does nothing when `due_at` is still in the future (another
session answered it a moment ago, so one question cannot advance twice); a correct answer moves it up, a wrong one sends
it to box 1 and counts the miss. The reply is `{number, correct, correctOptionIndex, explanation, answeredCount,
totalCount, box, nextDueAt}`. A repeated POST gets the first result with the same box and date. If the schedule update
failed the first time, the repeat tries it again (keyed on "no schedule outcome yet"); a failure never hides the answer
result. If the item is gone, `box` and `nextDueAt` are null. A review answer changes only `review_items`: no attempt,
result or serving is written.

**Summary.** `GET /api/review/summary` returns `{dueCount, totalCount, nextDueAt, boxes[5]}` (items per box 1 to 5;
`nextDueAt` is the earliest future due time, null if none).

## 5. REST API

All JSON. Auth = session cookie from `/api/auth/login`. "Signed in" endpoints return 401 without a session.
CSRF is disabled for `/api/**`.

| Method | Path | Purpose | Auth |
|---|---|---|---|
| POST | `/api/auth/register` | Create a user. Body `{username, password, confirmPassword}`. 400 `{success: false, message}` for invalid input (rules in 4.1), mismatched passwords or a taken name. | Public |
| POST | `/api/auth/login` | Sign in, store the security context in the session. 401 `{success: false, message}` for blank fields or wrong credentials. Clears the old session's attributes and changes the session id. | Public |
| POST | `/api/auth/logout` | Invalidate the session. | Public |
| GET | `/api/settings` | The signed-in user's settings, `{timedAssessments}`. | Signed in |
| PUT | `/api/settings` | Save `{timedAssessments}`; returns the saved settings. Applies to assessments started afterwards. | Signed in |
| GET | `/api/assessment/time-limits` | Effective limits per level in seconds, `{junior: {multipleChoice, codeReview, design}, ...}`. | Signed in |
| POST | `/api/assessment/generation?level={junior\|mid\|senior}` | Start (202) or resume (200) preparing an assessment; returns `GenerationStatus`. 400 unknown level, 409 `{message, level}` another level in progress, 502 Claude CLI missing, 503 queue full. | Signed in |
| GET | `/api/assessment/generation` | `GenerationStatus` of the session's job (`source`: `GENERATED`, `BANK`, `MIXED` = some groups from the bank, the rest generated). The POST can answer 202 with `status: DONE`, `source: BANK` when the bank built the assessment. 404 none. | Signed in |
| DELETE | `/api/assessment/generation` | Cancel the session's job and forget it. 204; 404 none. | Signed in |
| POST | `/api/assessment/start` | Hand out the prepared assessment and start the `mc` section (`AssessmentView`). 404 no job; 409 not ready, failed or cancelled. | Signed in |
| POST | `/api/assessment/advance` | End `mc` or `review`, start the next section. Returns `{timing, late}`. 409 on state conflicts. | Signed in |
| GET | `/api/assessment/timing?assessmentId=` | The current section's `timing`, read-only. Called every 5 minutes during a section to keep the session alive. 409 if no such active assessment. | Signed in |
| POST | `/api/assessment/submit` | Submit the design answer and finish. Returns `{resultId, correctCount, totalCount, multipleChoiceResults, timeUsed, limits, late, focusLoss, points, endedByLeaving}` (`points`: multiple-choice points and the maximums). 409 on state conflicts. | Signed in |
| POST | `/api/assessment/end` | `{assessmentId, section, multipleChoiceAnswers, reviewAnswer, designAnswer}` after the candidate left the page a second time: takes the current section's answers (counted only within `GRACE` of that leave), leaves the sections not reached unanswered, and finishes as `submit` does, with `endedByLeaving: true`. 409 before the second leave or on state conflicts; `advance` is refused after it. | Signed in |
| POST | `/api/assessment/focus` | `{assessmentId, state: "left" | "back"}`: the candidate left the page or came back. 204; 409 if no such active assessment; 400 for an unknown state. | Signed in |
| GET | `/api/assessment/results/{id}/evaluation` | `EvaluationView {parts, totalPoints}`: per answer `{key (review, design; coding, coding2, classic in older results), status, score, points, maxPoints, feedback, question, items}`; `question` and `items` (`GradedItem`) only once graded; `totalPoints` out of 100 once both are graded. `Cache-Control: no-store`. 404 if missing or not the user's. | Signed in, owner only |
| GET | `/api/assessment/results/{id}/review/{key}` | `ReviewView` of one graded part (`key` `review` or `design`): `{key, status, available, title, context, scenario, code, requirements, answer, feedback, score, points, maxPoints, items[{label, category, location, line, text, fix, weight, earned, verdict, note}]}`. Used by the result panel. `Cache-Control: no-store`. 404 (no body) if missing, not the user's, unknown key or no such part; 409 `{message}` while that part is `PENDING`. | Signed in, owner only |
| GET | `/api/learning` | Topic overview for Learn from Mistakes. `Cache-Control: no-store` (since 2026-12-22). | Signed in |
| GET | `/api/learning/results` | Past assessments, newest first: `[ResultSummary {id, level, levelLabel, completedAt, correctCount, totalCount, multipleChoicePoints, multipleChoiceMaxPoints, parts[{key, status, points, maxPoints}], totalPoints, maxPoints, timeUsed}]`. At most the newest 100 results. `parts[].key` is `review`, `design` (`coding`, `coding2` in older results; `[]` for a result with no graded rows, then `maxPoints` is the multiple-choice maximum); `points` and `totalPoints` are null until graded; `[]` for a new user. No question text. `Cache-Control: no-store`. | Signed in |
| GET | `/api/learning/results/{id}` | `ResultDetail`: the summary fields plus `questions[{number, topic, scenario, code, question, options, yourAnswer, correctAnswer, correct, explanation}]` (answer key included: the result is submitted). `options` is null for old rows. `Cache-Control: no-store`. 404 (no body) if unknown or not the user's. | Signed in, owner only |
| GET | `/api/learning/trends` | `TrendsView {assessments[], averageSeconds, topics[]}`. `assessments`: the last 30 results, oldest first, each `{resultId, completedAt, level, mcCorrect, mcTotal, mcPoints, reviewPoints, designPoints, totalPoints, seconds {multipleChoice, codeReview, design}}`; the review, design and total points and each seconds value are null where not graded or not recorded. `averageSeconds`: mean per section over those, null when none. `topics`: every topic with an attempt, weakest first, each `{topic, attempts, accuracy, earlierAccuracy, recentAccuracy, trend (UP, DOWN, FLAT, NONE), series[{resultId, percent}]}`; `earlierAccuracy` and `recentAccuracy` are null when `trend` is `NONE` (fewer than 8 attempts). Empty lists for a new user. No question or answer text. `Cache-Control: no-store`. | Signed in |
| GET | `/api/bank/stats` | Counts of the question bank per level, group and topic (no question text). | Signed in |
| GET | `/api/bank/generation` | `BankGenerationStatus`: state `IDLE\|RUNNING\|STOPPING\|STOPPED\|COMPLETED\|FAILED`, phase, stop reason and message, options, run counters, last error, `usage` (source `CLI\|ESTIMATE\|NONE`, threshold, per-window percent and reset time). | Signed in |
| POST | `/api/bank/generation` | Start the generator `{levels, targetMcPerLevel, acknowledgeNoGauge}`. 202 status; errors `{message, code, resetsAt?}`: 400 `NO_LEVEL`/`UNKNOWN_LEVEL`/`BAD_TARGET`, 403 `DISABLED`, 409 `ALREADY_RUNNING`/`REVIEW_DISABLED`/`USAGE_THRESHOLD`/`NO_GAUGE`, 502 claude missing. | Signed in (any user) |
| DELETE | `/api/bank/generation` | Stop: 202 with state `STOPPING`, or 200 with the current status when nothing runs. | Signed in |
| POST | `/api/practice/start` | Start a practice session. Body `{level, topics, count}`: `level` junior, mid or senior; `topics` a list of topic names (missing or empty = all 14); `count` 1 to 20 (missing = 10). Reply `QuizView {sessionId, source, level, requested, served, shortfall, message, questions[{number, topic, scenario, code, question, options}]}`; no correct index, explanation or bank id. `shortfall` is true and `message` set when fewer than `count` questions exist. `Cache-Control: no-store`. Errors `{message}`: 400 bad level, count, topics or body; 401 unknown user; 409 an assessment is running, or `{message, code: "EMPTY"}` when the bank has no question for the level and topics; 429 more than `practice.max-starts-per-hour` starts in the last hour. A bad request does not use a start; an empty-bank start does. | Signed in |
| POST | `/api/practice/answer` | Check one answer. Body `{sessionId, number, answer}` (`number` from 1, `answer` the index in the shown options). Reply `{number, correct, correctOptionIndex, explanation, answeredCount, totalCount}`: the key of that question only. `Cache-Control: no-store`. Errors `{message}`: 400 missing field, unknown number, an index outside the options or an unreadable body ("The answer could not be read."); 409 no session, another user's, another id or a review session ("This practice session was replaced..."). Idempotent: a repeat for an answered question returns 200 with the first result (the new `answer` is ignored). | Signed in |
| GET | `/api/review/summary` | `ReviewSummary {dueCount, totalCount, nextDueAt, boxes}`: questions due now, questions in the schedule, the earliest future due time (null if none) and a list of 5 counts (box 1 to 5). All zeros for a user without mistakes. `Cache-Control: no-store`. | Signed in |
| POST | `/api/review/start` | Start a review session of due questions. Optional body `{count}` (missing or null = 10; 1 to 20). Reply: the `QuizView` of practice with `source` `REVIEW`, `level` null, `requested` = count, `served`, `shortfall`, `message` ("Only N questions are due for review." when short) and `questions[{number, topic, scenario, code, question, options}]` with the options shuffled again; no key, explanation or item id. `Cache-Control: no-store`. Errors `{message}`: 400 count outside 1 to 20 or an unreadable body ("The request is not valid. Check the number of questions."); 401 unknown user; 409 an assessment is running, or `{message, code: "NOTHING_DUE"}` when no usable question is due; 429 more than `review.max-starts-per-hour` starts in the last hour. A bad count does not use a start. Replaces the session's practice or review session. | Signed in |
| POST | `/api/review/answer` | Check one review answer and reschedule its question. Body `{sessionId, number, answer}`. Reply `{number, correct, correctOptionIndex, explanation, answeredCount, totalCount, box, nextDueAt}`: the key of that question only, and the box and due time the schedule gave it (null if its item is gone). `Cache-Control: no-store`. Errors `{message}`: 400 missing field, unknown number, an index outside the options or an unreadable body ("The answer could not be read."); 409 no session, another user's, another id or a practice session ("This review session was replaced. Start a new one."). Idempotent: a repeat returns the first result and never moves the schedule twice. | Signed in |

Page URLs (`/login`, `/register`, `/dashboard`, `/settings`, `/learn`, `/interview/**`, `/results/**`, `/progress`, `/practice`, `/review`) are forwarded to
`index.html` by `SpaController` and are public, as are `/`, `/index.html`, `/css/**`, `/js/**`.

## 6. Data model

Schema is created and altered by Hibernate with `spring.jpa.hibernate.ddl-auto: update`; there are no migration
scripts. New columns must be nullable or have defaults so existing rows keep working. Queries are JPQL so they run
on both H2 and PostgreSQL.

| Entity (table) | Key fields | Relations |
|---|---|---|
| `User` (`users`) | `username` (unique, 50), `password` (BCrypt hash), `role` (default `USER`), `timedAssessments` (nullable; null means timed) | One user has many `AssessmentResult`s (no back-reference collection). |
| `AssessmentResult` (`assessment_results`) | `seniority`, `correctCount`, `totalCount`, `completedAt`, `multipleChoiceSeconds`, `codeReviewSeconds`, `designSeconds` (nullable; `codingSeconds` and `secondCodingSeconds` only in rows from before 2026-12-21), `classicAnswer` (only in rows from before 2026-12-13), `timesLeft`, `secondsAway` (leaving the page; null in older rows) | Many-to-one `user`; one-to-many `attempts` (ordered by `questionNumber`) and `evaluations`, both cascade-all with orphan removal. |
| `QuestionAttempt` (`question_attempts`, index on `topic`) | `questionNumber`, `topic`, `scenario`, `code`, `question`, `yourAnswer`, `correctAnswer` (as text, since options are shuffled), `correct`, `explanation`, `optionsJson` (column `options_json`, TEXT, nullable: all four options in the order shown, a JSON array of strings; null in rows saved before 2026-12-22) | Many-to-one `result`. |
| `AnswerEvaluation` (`answer_evaluations`) | `type` (`CODE_REVIEW`/`DESIGN`; `CODING`/`SECOND_CODING`/`CLASSIC` in older rows), `answer`, `status` (`PENDING`/`DONE`/`FAILED`), `score` 0-100, `feedback`, `gradedAt`, `problemJson` (the question, with its planted issues or rubric), `detailsJson` (TEXT: the graded items); older columns kept for old rows: `testsPassed`, `testsTotal`, `qualityScore`, `referenceSolution`, `solutionVerified` | Many-to-one `result`; one `CODE_REVIEW` and one `DESIGN` per result (older results: one or two coding answers, some also a `CLASSIC`). |
| `ReviewItem` (`review_items`, since step 2d) | `contentHash` (column `content_hash`, 64, the `QuestionFingerprint`), `attemptId` (column `attempt_id`, the newest attempt of the question; **no foreign key**, a missing row is skipped), `leitnerBox` (1 to 5), `dueAt`, `lastReviewedAt` (nullable), `timesCorrect`, `timesWrong`, `createdAt`, `version` (`@Version`, column `version`, `bigint default 0`, so rows from before the column hold 0, never null) | Many-to-one `user` (FK `fk_review_items_user` to `users`); unique key `uk_review_items_user_hash` on (`user_id`, `content_hash`): one item per user and question text; index `idx_review_items_user_due` on (`user_id`, `due_at`). |

```
users 1---* assessment_results 1---* question_attempts
                               1---2 answer_evaluations
users 1---* review_items   (attempt_id points at a question_attempts row, no foreign key)
```

Question bank (not in the diagram): `bank_mc_questions` (level, group, topic, kind, content hash unique, `retired`,
`times_used`, `last_used_at`, `source`, `model`; JSON text column for the wrong answers). The table
`bank_coding_questions` stays in existing databases but is no longer mapped; `CodingQuestionsRetirement` marks its rows
retired at every start. Both have a `seniority` enum column in `EnumCheckConstraints`.

`bank_servings` (`BankServing`): `user_id` (FK `users`), `question_type` (`MC`; `CODING` in older rows), `question_id` (no FK: bank rows
are retired, not deleted), `first_served_at`, `last_served_at`, `times_served`; unique (user, type, question); written
at `POST /api/assessment/start`, one row per user and question. Since step 2c a second type `MCP` (`BankServing.PRACTICE`) marks a question the user answered in practice: it is written only after an answer, once per user and question (`times_served` counts the repeats), and only practice reads it. Assessments read only `MC`, so practising never makes a question "seen" there. No schema change: the type is a string column.

Not persisted: the in-progress assessment (HTTP session only).

## 7. Frontend structure

- **No build step.** `index.html` loads Vue 3 and Vue Router 4 from unpkg, then each component with a plain
  `<script>` tag, then defines the router and mounts the app. All styles are in `css/style.css` (CSS variables).
- **Global components.** Each file in `js/components/` declares a global `const` (for example
  `const AssessmentComponent = {...}`) with a template string. Shared constants and helpers are also globals, defined
  in the component file that owns them:
  - `SeniorityComponent.js`: `SENIORITY_LEVELS`, `loadTimeLimits()`, `limitMinutes()` (used by `AssessmentComponent`).
  - `LearningComponent.js`: `TOPIC_STATUS_LABELS` (used by `DashboardComponent`).
  - `AssessmentComponent.js`: polling and timer constants, `formatSeconds()`.
  - `AssessmentComponent.js` also holds the local `GradingItems` component (graded items with their verdicts).
  - `ResultPanel.js`: the modal of the result page (`<result-panel>`, global `ResultPanel`, `PANEL_VERDICTS`); loaded before `AssessmentComponent.js`, which registers it. The page keeps the loaded parts per result and resets them when polling restarts.
  - `ProgressComponent.js`: `formatDuration()` ("15 min 20 s") and the `PROGRESS_*` constants; reads `formatResultDate()` from `ResultsHistoryComponent.js`. Charts are hand-written inline SVG and CSS bars (no library); each has a `<details>` with a real table.
  - `QuizRunner.js` (component `QuizRunner`; props `session`, `answerUrl`, `againLabel`, `backLabel`; events `done`, `again`, `back`) reads `OPTION_LETTERS`, `OPTION_KEYS` and `isTextTarget` from `AssessmentComponent.js` when it runs. It defines two constants, `QUIZ_SESSION_REPLACED` ("This practice session was replaced") and `QUIZ_REVIEW_SESSION_REPLACED` ("This review session was replaced"), the starts of the server's 409 texts, to show "Start again" after a replaced session. Practice (`/api/practice/answer`) and review (`/api/review/answer`) both use it.
  - `ReviewComponent.js` (global `ReviewComponent`, route `/review`): `REVIEW_COUNT` (10); shows the summary (due, total, next due time, questions per box 1 to 5), a start button and a `QuizRunner` with `answer-url="/api/review/answer"`; reads `formatResultDate()` from `ResultsHistoryComponent.js`. All text is shown with `{{ }}`.
  - `PracticeComponent.js`: `PRACTICE_TOPICS` (a hardcoded copy of `AssessmentSchema.TOPICS`, same names and order; keep both in sync), `PRACTICE_COUNTS` (5, 10, 15, 20) and `PRACTICE_DEFAULT_COUNT`; reads `SENIORITY_LEVELS` from `SeniorityComponent.js`.
  - `ResultsHistoryComponent.js`: `RESULT_PART_LABELS`, `formatResultDate()`, `resultPartText()` (used by `ResultDetailComponent`). `ResultDetailComponent.js` reads `OPTION_LETTERS`, `formatSeconds()` and `GRADING_POLL_INTERVAL_MS` / `GRADING_POLL_TIMEOUT_MS` from `AssessmentComponent.js`, and uses `ResultPanel`.
- **Script load order matters** (current order): `AppNavbar`, `LoginComponent`, `RegisterComponent`,
  `LearningComponent`, `DashboardComponent`, `SeniorityComponent`, `ResultPanel`, `AssessmentComponent`,
  `ResultsHistoryComponent`, `ResultDetailComponent` (both after `AssessmentComponent`, whose globals they read), `ProgressComponent` (after `ResultsHistoryComponent`, whose `formatResultDate` it reads), `QuizRunner` (after `AssessmentComponent`, whose globals it reads), `PracticeComponent` (after `QuizRunner` and `SeniorityComponent`), `ReviewComponent` (after `QuizRunner` and `ResultsHistoryComponent`), `AssessmentSettings` (also defines the global `loadUserSettings()`, loaded before `SeniorityComponent`), `GenerationSettings`, `SettingsComponent` (Settings embeds `AssessmentSettings` and `GenerationSettings`; no new route). `AppNavbar` must precede every page that uses it;, and a file defining a global must precede its
  users when the global is read at load time.
- **Keyboard and screen readers.** The review and design answers are plain textareas (Tab moves focus as usual).
  `AssessmentComponent` adds one `keydown`
  listener on `document` in `mounted` (removed in `unmounted`) for the multiple-choice shortcuts (A-D, 1-4, Enter);
  it ignores text fields, modifier keys and open dialogs. Time warnings (5 and 1 minute, once per section) go to a
  single visually hidden `aria-live="assertive"` region rendered for the whole page. Level cards are native radio
  inputs in a `fieldset`. The `.sr-only` class in `style.css` hides content visually only.
- **Routing.** `createWebHistory`. Routes: `/` -> `/dashboard`, `/login`, `/register`, `/dashboard`,
  `/interview/seniority`, `/interview/assessment` (query `level`), `/settings`, `/learn`, `/results`
  (`ResultsHistory`), `/results/:id` (`ResultDetail`), `/progress` (`Progress`), `/practice` (`Practice`), `/review` (`Review`). `meta.requiresAuth` plus the `localStorage` guard.
  `/review` is forwarded by `SpaController` and allowed in `SecurityConfig` like the other page URLs. `AppNavbar` is a `<header>` with
  an inner `<nav aria-label="Main">` holding the links Dashboard, Practice, Review, Results, Progress, Learn; the Review link
  shows "(N)" when `GET /api/review/summary` says N questions are due (read when the bar is created; a failed request leaves the link without a number, and the
  screen-reader label is "Review, N due"). The dashboard has "Practice", "Review mistakes" (with a "N due" badge from the same endpoint), "Results
  History" and "Your Progress" cards.
- **A new page touches three places** (besides its component file and its `<script>` tag in `index.html`):
  1. the route in `index.html`;
  2. the path list in `SpaController` (so a refresh serves `index.html`);
  3. the `permitAll` list in `SecurityConfig` (so the page URL itself is not answered with 401).

## 8. Cross-cutting rules

- **Security boundary.** Never sent to the browser before submit: correct option indexes and explanations. Never
  sent before grading: the planted issues of the code review and the design rubric. `AssessmentView`,
  `CodeReviewView`, `DesignView`, `EvaluationView` and `LearningOverview` are the filtered shapes. Snippet runs use an
  empty environment so they cannot read secrets such as `ANTHROPIC_API_KEY`.
- **The answer key** of the review and design is sent only by `GET .../evaluation` and `GET .../review/{key}`, after that part is graded and to
  the owner; never in `AssessmentView` or any endpoint that works during an assessment.
- **Results history and progress reads** (`GET /api/learning/results`, `/results/{id}` and `/trends`) send `Cache-Control: no-store`, require sign-in, and answer 404 with no body for an unknown id or another user's result. They hold the answer key only of results that are saved, so submitted. `GET /api/learning` stays free of question text, and so does `/trends` (the progress queries select only the columns they need).
- **Practice mode** (`/api/practice/**`, 4.7): the correct index and the explanation of a question go to the browser
  only in the reply to the answer of that very question, so a user cannot read the key before answering.
  `QuizView` carries no key, explanation or bank id. Only the first answer of a question counts (record under the
  session's lock, so two parallel requests agree on one result); a repeat gets that first result again with 200 and
  changes nothing. The session sits in the HTTP session and names its user;
  an answer is refused (409) when the session is missing, belongs to another user or has another id, and login clears
  the old session's attributes, so a session never carries over to another user. Start and answer replies are
  `no-store`. A start answers 409 while an assessment is running in the same HTTP session, so practice cannot be used
  to meet the assessment's questions first (the same bank rows). Starts are limited per user to
  `practice.max-starts-per-hour` (default 30, 429), counted in memory. Topic names in a request are matched to the
  fixed list and shortened in error messages (40 characters, control characters removed). Answers per day are not
  limited (section 10).
- **Review mode** (`/api/review/**`, 4.8): same rules as practice, plus these. The correct index and the explanation
  go out only in the reply to the answer of that question, never in the start reply (`QuizView` has no key and no
  review item id). Everything is owner only: due items are read by user id, the snapshots by `findByIdsForUser` (the
  user's own attempts), and an answer reschedules through `findByIdAndUserId`, so another user's id looks like a
  missing item. The session is bound to the user and its id, and a session of the other source (practice) is refused
  with 409. A repeated answer is idempotent and cannot move the schedule twice; an item that is no longer due is not
  advanced (`ReviewItem.reviewed`), and the `@Version` column makes two writers of one row lose or retry instead of
  both winning. The schedule is written after the result is committed, in its own transactions, so a failure never
  loses an assessment result. Replies of summary, start and answer are `no-store`. A start answers 409 while an assessment
  is running in the same HTTP session (the summary does not). Starts are limited per user to
  `review.max-starts-per-hour` (default 30, 429), counted in memory in a separate limiter from practice. Logs name item
  ids and exception classes only, never question text. Answers per day are not limited.
- **Bank rows are never serialized.** Bank-built questions become `GeneratedAssessment` objects in the session, with answers
  and explanations server-side exactly as with live generation; `GenerationStatus` carries no ids or refs.
- **Untrusted code** (the model's multiple-choice snippets; candidates no longer submit code) is screened by
  `SourceGuard.violation` before it is compiled: processes, `System.exit`/`halt`, network, files (including a file
  name passed to `PrintWriter`/`PrintStream`/`Formatter`), reflection and code loading (also `forName`,
  `getMethod`, `invoke`, `newInstance`), and changes to JVM state. Unicode escapes are translated, comments and
  literals blanked, `::` treated like `.`. `SnippetProgram.build` screens the snippet before
  wrapping it. The guard is defence in depth, not isolation; only `DockerSandbox` isolates.
- **Sign-in rules** (`AuthController`, `SecurityConfig`): validated registration (4.1); login clears every attribute of
  an existing session and changes its id (the session is not invalidated, see the 2026-12-22 decision); CORS allows
  only the origin `http://localhost:8090` (credentials allowed; methods GET, POST, PUT, DELETE, OPTIONS), the same
  port as `server.port`; the session cookie is `SameSite=Lax`; CSRF is off for `/api/**`.
- **Candidate text in grading prompts** is data: delimiters with a random per-call token and neutralised tags (4.4).
- **Server is the source of truth** for anything that affects scoring: which section is open, time limits,
  deadlines, lateness, time used, scores. The browser only displays and auto-triggers.
- **LLM constraints.** Only `LlmClient` calls the model, always by starting `claude -p` (see the 2026-12-18 CLI
  decision). Up to `llm.max-concurrent` (default 4) processes at once, fair FIFO semaphore; a generation uses up
  to 5 (3 multiple-choice writers, the review writer and the design writer), grading 1, no priority between them. Each call's time limit
  is `llm.read-timeout` + `llm.read-timeout-per-1000-tokens` per 1000 output tokens, at most `llm.max-read-timeout`
  (5 min + 1 min per 1000, cap 25 min); at the limit the process and its children are killed and the call is retried
  once. An interrupt (cancelled job) kills the process and is never retried. The user prompt
  goes in through stdin; the system prompt through `--system-prompt-file` (temp file: the Windows command line is
  limited); the schema through `--json-schema` as inline JSON (`JsonSchemas.sanitizeForClaude`; on Windows quotes are
  escaped by `escapeQuotesForWindows`); the answer is `structured_output` of the JSON result (fallback `result`) and
  is validated again in Java (length limits are only description text). `CLAUDE_CODE_MAX_OUTPUT_TOKENS` carries
  `Prompt.maxTokens`; `MAX_THINKING_TOKENS=0` turns thinking off. `ANTHROPIC_*_KEY`/`_TOKEN` variables are removed
  from the process environment so the sign-in is used. The CLI runs with no tools, settings, MCP or slash commands,
  in an empty temp folder. Retries: none for a timeout; 429 and 5xx up to 3 attempts (2 s, 4 s); a subscription usage
  limit is not retried. Prompts are never
  logged. Prompts treat candidate answers as data (system prompt says to ignore
  instructions inside them) and truncate long answers.
- **Time** comes from the injected `java.time.Clock` in `AssessmentController`, so tests can move it (see
  `AssessmentControllerTest`). Exceptions exist (section 12).
- **Error format.** `{"message": "..."}` with a fitting status: 400 bad input, 401 not signed in, 404 not found or
  not yours, 409 state conflict, 502 LLM failure, 503 generation queue full. The auth endpoints use `{"success": false, "message": ...}`.

## 9. Configuration

| Setting | File | Value now | Notes |
|---|---|---|---|
| `spring.profiles.active` | `application.yaml` | `h2` | **Temporary.** Remove the line to use PostgreSQL; data in the H2 file is not migrated. |
| `server.port` | `application.yaml` | `8090` | HTTP port. The CORS origin in `SecurityConfig` is fixed to `http://localhost:8090`, so change both together. |
| `server.servlet.session.cookie.same-site` | `application.yaml` | `lax` | The session cookie is not sent with cross-site POSTs (stands in for CSRF tokens on `/api/**`). No `Secure` flag is set. |
| `spring.web.resources.cache.cachecontrol` | `application.yaml` | `no-cache`, `must-revalidate` | Static files are revalidated on every load (no build step, no versioned URLs). |
| `spring.jpa.show-sql` | `application.yaml` | `false` | SQL is not logged. |
| `spring.datasource.*` | `application.yaml` | PostgreSQL on `localhost:5432` | Credentials are in the file (see Known issues). |
| `spring.datasource.*`, `spring.jpa.properties.hibernate.dialect` | `application-h2.yaml` | H2 file DB `./data/interviewer`, `MODE=PostgreSQL`, H2 dialect | **Temporary**, with `runtimeOnly 'com.h2database:h2'` in `build.gradle`. |
| `spring.jpa.hibernate.ddl-auto` | `application.yaml` | `update` | Schema managed by Hibernate. |
| `assessment.time-scale` | `application.yaml` | `1.0` | Same as the code default. Lower it only for short test runs. Must be > 0. |
| `llm.command` | `application.yaml` | env `LLM_COMMAND`, default `claude` | The Claude Code CLI. When not on the PATH, `~/.local/bin` is tried; a value with a slash is used as is. |
| `llm.model` | `application.yaml` | env `LLM_MODEL`, default `claude-sonnet-5-5` | Passed as `--model`. |
| `llm.read-timeout`, `llm.read-timeout-per-1000-tokens`, `llm.max-read-timeout` | `application.yaml` | `PT5M`, `PT1M`, `PT25M` | Time limit of one CLI run: base plus 1 min per 1000 output tokens the call may write, capped (stories call 12 min, code review 11 min). A timeout is retried once. |
| `llm.max-concurrent` | `application.yaml` | env `LLM_MAX_CONCURRENT`, default 4 | How many `claude` processes may run at once (values below 1 mean 1). 1 restores serial calls. |
| `code-runner.docker.enabled` | `application.yaml` | `false` | Run code in throw-away containers. Docker is checked (daemon and image) at first use and every 5 minutes; if it does not answer, the local sandbox is used (one WARN per change). `CodeRunner` logs the sandbox at startup. |
| `code-runner.docker.image` | `application.yaml` | `eclipse-temurin:21-jre` | Pull it beforehand: runs use `--pull never`. |
| `code-runner.docker.memory`, `pids-limit` | `application.yaml` | `256m`, `64` | Container limits (`--memory`, `--memory-swap`, `--pids-limit`). |
| `code-runner.docker.timeout` | `application.yaml` | `10s` | Per run; longer than the local 4 s because of container start, so tests get more wall time with Docker. |
| `llm.usage.stream` | `application.yaml` | `auto` | `auto`: CLI runs with `stream-json --verbose` and usage is read from `rate_limit_event`; falls back to json once if no result arrives. `off`: json only. |
| `llm.usage.windows`, `llm.usage.estimate-budget-usd-5h` | `application.yaml` | `five_hour,seven_day`, `0` | Windows that count; dollar budget for the labelled estimate (0 = none). |
| `bank.generation.enabled`, `usage-threshold`, `hard-stop` | `application.yaml` | `true`, `0.90`, `0.95` | Switch (403 when off); soft stop between batches; hard stop that cancels the running call. |
| `assessment.use-bank`, `assessment.bank.max-seen` | `application.yaml` | `true`, `3` | Build assessments from the question bank (all of it, or whole multiple-choice groups); at most this many bank questions may be ones the candidate was already served (0 = never repeat). |
| `assessment.review.enabled` | `application.yaml` | `true` | Blind review of the multiple-choice questions and the rewrites it triggers (about one more minute per assessment). The bank generator refuses to run when it is `false` (409 `REVIEW_DISABLED`). |
| `practice.max-starts-per-hour` | `application.yaml` | env `PRACTICE_MAX_STARTS_PER_HOUR`, default 30 | Practice sessions one user may start in a rolling hour; more get 429. In memory, so a restart resets it. |
| `review.max-starts-per-hour` | `application.yaml` | env `REVIEW_MAX_STARTS_PER_HOUR`, default 30 | Review sessions one user may start in a rolling hour; more get 429. Counted apart from practice, in memory, so a restart resets it. |
| `bank.generation.max-consecutive-failures`, `backoff-initial`, `backoff-max` | `application.yaml` | `5`, `30s`, `5m` | Failed batches in a row that end the run; wait after a failure. |
| `bank.generation.max-empty-batches` | `application.yaml` | `10` | Successful batches in a row that add no question (all rejected or duplicates) end the run. |

Constants in code worth knowing: `AssessmentController.GRACE` (60 s), `AssessmentGenerator.groupTokens`
(7000 / 6400 / 5000 for the story / code / concept calls), `multipleChoiceTokens` (rewrite call: 1000 + 1500 x
questions), `MAX_CODE_REVIEW_TOKENS` (6000), `MAX_DESIGN_TOKENS` (3000), `GradingService.MAX_ANSWER_CHARS` (12000), `CodeRunner.DEFAULT_TIMEOUT` (4 s), grading queue size 20, `GenerationJobs.QUEUE_CAPACITY` (4 waiting generation jobs besides the running one), frontend poll interval 5 s and
poll timeout 15 min.

## 10. Known issues and limits

- Snippet runs are isolated only with `code-runner.docker.enabled` (Docker was not installed on the dev machine on
  2026-12-15, so the container path is unit-tested on its command line only). The local sandbox has time, memory,
  stack, CPU, output and environment limits and the `SourceGuard` screen, but no file-system or network isolation;
  known guard gaps include file reads through less common APIs (`ZipFile`, `JarFile`) and writing through a
  variable passed to `PrintWriter`. On Windows the host cannot cap total process memory.
- Temporary test-phase setting: the `h2` profile is active (`spring.profiles.active: h2` in `application.yaml`), so the app runs on the H2 file `./data/interviewer`. PostgreSQL has not been run with the current version, and nothing migrates H2 data into it.
- In-progress assessments live in the in-memory HTTP session: a restart loses them, and the app cannot run as more
  than one instance without sticky or shared sessions.
- Background grading is in memory; a restart marks unfinished grading `FAILED`, and it is not retried (the question is stored in `problem_json`, so a retry could be added).
- No session timeout is configured, so the default of 30 idle minutes applies. During a section the page checks in
  every 5 minutes (`GET /api/assessment/timing`), so the session stays alive however long the section is. If the tab
  is closed or the computer sleeps for over 30 minutes, the session, the assessment in progress and the sign-in are
  lost.
- Generation jobs live in memory: a restart loses them (polling then gets 404). One generation runs at a time for
  the whole app; it runs up to 4 `claude` processes at once and shares the `llm.max-concurrent` slots with grading.
  Four parallel processes mean more rate-limit (429) and memory pressure (roughly 200-300 MB each);
  `LLM_MAX_CONCURRENT=1` restores serial calls. Each multiple-choice call sees only its own group's plan lines, and
  the local sandbox's 4 s run timeout may fire on a loaded machine (a timed-out snippet run only skips that check). Leaving the page does not cancel a running job; it
  finishes and expires 30 minutes later. A cancel kills the CLI process and its children; whether Anthropic
  stops counting the request then is not verified.
- `AssessmentSchema.MAX_*` length limits reach Claude only as description text (`--json-schema` has no length bounds). Java enforces them with a 1.5x
  tolerance (`MultipleChoiceChecks.lengthProblems`, `toCodeReview` / `toDesign` through `MultipleChoiceChecks.checkLength`).
- A call that hits its time limit twice fails with "Claude took too long to answer (more than N minutes, tried
  twice). Please try again." Verify real durations on the first live runs (log "Part ... finished in N s" and
  "Prepared a ... assessment in N s").
- CLI risks: `--system-prompt-file` is not in `claude --help` (works in the reference app `imece`, may change); flags
  depend on the installed CLI version; about 2 s cold start and the system prompt cost on every call; whether
  `MAX_THINKING_TOKENS=0` really turns thinking off on the heavy prompts is not verified; a `.cmd` wrapper of the CLI
  on Windows would break the inline schema (quotes, `%`, `&`); user-level files of the CLI may still be read.
- Live-generated questions are not saved into the bank; the hybrid build uses whole groups only (no mixing inside a group), re-reads the bank when the job
  runs (a bank that became complete meanwhile is still treated as a hybrid at best), and the live groups' blind review
  does not see the stored questions. Servings are written one row per transaction (not
  atomic with `times_used`); a failure there is logged and ignored.
- Database credentials are committed in `application.yaml`.
- Vue and Vue Router load from unpkg by major version only (`vue@3`, `vue-router@4`), without pinning or integrity
  hashes, and need internet access.
- Results history (since 2026-12-22, `/results`): old attempts are not backfilled. Results saved before then have no `options_json`, so their questions show only your answer and the correct answer, and they cannot feed spaced repetition later. Results with the older coding layouts list `coding`/`coding2` parts in the Total cell; their coding answers have no detail panel. The list shows only the newest 100 results (`LearningService.MAX_RESULTS`); older ones are not reachable from the page. `GET /api/learning` (the overview) still loads all of the user's results with their evaluations, including the TEXT columns, just to compute totals. Grading by the model alone can
  be inconsistent between runs; its verdicts are per item and the score formula is fixed, which limits but does not
  remove that.
- Progress page (since 2026-12-22, `/progress`): the topic table and its trend use all of the user's attempts, while the points chart, the time bars and `averageSeconds` use only the last 30 assessments (the time bars show the last 10 of them). A topic trend needs 8 attempts and a change of 15 percentage points (`Trends.MIN_ATTEMPTS_FOR_TREND`, `TREND_POINTS`); with ten topics per assessment that is several assessments, so most topics show "Not enough data" at first. The chart scales review and design points to a share of 30 with the constant `PROGRESS_PART_MAX` in `ProgressComponent.js`, so the frontend repeats `AssessmentPoints.ANSWER_MAX` (hardcoded). It is harmless today because results from the older coding layouts have null `reviewPoints` and `designPoints` and are skipped on those two lines; if the weights change, the constant must change too. Points of different levels are drawn on one line (not filtered); the table shows the level.
- The result panel is reachable from a past result (`/results/:id`, "Open details"). The panel's `line` is the first line mentioning the issue's `location`, a heuristic. The answer key sits in `problem_json` in plain text (readable by whoever reads the database). When review and design questions are stored in the bank (step 2), a question served again would reveal its key from an old result: `pickFull` must then exclude questions the user already has a result for.
- Practice mode (since 2026-12-22, `/practice`):
  - Only starts are limited (`practice.max-starts-per-hour`); there is no cap on answers per day. A session has at most 20 questions, so a signed-in user can still read the whole bank of a level by starting sessions (up to 30 x 20 questions an hour) and answering each one to see its key. Registration is open, so anyone can become such a user.
  - The limit and the sessions are in memory: a restart resets the count and ends running practice sessions (the next answer gets 409 "replaced"). Several app instances would need shared sessions.
  - A practised question can appear in a later assessment (assessments read only `MC` servings; practice is kept apart on purpose), so a candidate may already know its key. This is accepted. Questions seen in assessments or practice are served last in practice, not never.
  - The topic list is duplicated in the frontend (`PRACTICE_TOPICS` in `PracticeComponent.js` repeats `AssessmentSchema.TOPICS`). A new topic needs both changed.
  - The rate limit counts a start after the input is checked (a bad request is free), but a valid start that finds nothing (409 `EMPTY`) is counted.
  - Practice results are not saved: no points, no trend, no entry in Learn from Mistakes, no history. Only the `MCP` serving remains.
  - Checked by compiling and tests only; keyboard shortcuts, focus moves and the screen-reader text of `QuizRunner` and the form were not tried in a browser.
- Review mode (since 2026-12-22, `/review`, 4.8):
  - No backfill: attempts saved before `options_json` existed never create items, and an assessment finished before the feature shipped created none, so only assessments finished afterwards make questions due.
  - Only multiple-choice questions are scheduled. The code review and design answers are not.
  - An item whose snapshot cannot be rebuilt (attempt row gone or not the user's, options missing, not 4 distinct options, correct answer not among them) is pushed 365 days ahead (`ReviewScheduler.UNUSABLE_POSTPONE`) when a session reads it; it is not deleted and a new miss of the same question brings it back. It also stops counting as due.
  - The start limit is in memory: a restart resets it and ends running review sessions (the next answer gets 409 "replaced").
  - Two HTTP sessions of one user (two browsers) share no session state. The schedule is protected anyway: an answer is applied only while the item is due, and the `@Version` column settles two writers, so the second answer shows the item's current box and date. Practice and review share one session attribute, so starting one in a tab replaces the other session of that browser session.
  - Answers are not capped per day (only starts are), as in practice. The key of a question is sent after its answer; the user has seen that question in an assessment already.
  - The "same question" test is exact on the normalized text (lower case, white space collapsed), so a re-worded question is a different item.
  - The summary and the due count are not live: the navbar and the dashboard read them when they load.
  - Checked by compiling and tests only; the page, the navbar number, the dashboard card and the keyboard and screen-reader behaviour were not tried in a browser.
- Open security points (reviewed 2026-12-22, see the decision of that date):
  - Any signed-in user can start and stop the global question bank generator (no admin role); `bank.generation.enabled` is the only switch.
  - No brute-force protection on login (no attempt limit, delay or lockout).
  - The session cookie has no `Secure` flag; set it when the app is served over HTTPS.
  - The candidate code runner and its sandbox were not reviewed (see also the first point of this section).
  - Username enumeration: register answers differently for a taken name.
  - Registration is open to anyone who can reach the app (no invitation, approval or limit), so every point above and the practice harvesting limit apply to any visitor.

## 11. Decisions

Format: date, decision, reason, alternatives rejected. Entries dated 2026-12-11 record decisions already visible in
the code when this document was created; where the code does not say why, this is stated.

**2026-12-11: Assessments in progress are held in the HTTP session.**
- Decision: the generated assessment, including answers, reference solution and tests, is stored as
  `StoredAssessment` in the session; the browser gets filtered views and an `assessmentId`.
- Reason: answers stay server-side so the browser never receives the correct options before submitting (comment in
  `AssessmentController`).
- Alternatives rejected: sending the full assessment to the browser (would leak answers). Persisting in-progress
  assessments in the database: reason not recorded.

**2026-12-11: Per-section time limits, with the server as the authority.**
- Decision: three sections taken in order, each with its own limit from `Seniority`; the server tracks the current
  section, deadline and lateness; answers of a finished section are final; 60 s grace after each deadline; late
  answers are discarded and flagged `late`.
- Reason: scoring must not depend on the browser; the grace covers network delay and throttled background-tab
  timers (comment on `GRACE`); `serverNow` corrects for a wrong browser clock.
- Alternatives rejected: a single timer for the whole assessment, and client-only timing: reason not recorded.

**2026-12-21: The coding questions are replaced by a code review and an architecture design question (step 1).**
- Decision: an assessment is 10 multiple-choice questions, one code review (Java code with 3/4/5 planted issues by
  level) and one design question (scenario, requirements, weighted rubric), both answered in free text and graded by
  the model item by item (`COVERED` / `PARTIAL` / `MISSED`), scored by a fixed formula. Candidate code is no longer
  run: `JudgeProgram`, the hidden tests, the solution panel and `GET .../solutions` are removed; `CodeRunner`, the
  sandboxes and `SourceGuard` stay for the multiple-choice snippet check. The bank's coding questions are retired,
  not deleted (table kept, entity removed); the bank serves only multiple-choice groups, and review and design are
  always written live. Old results keep their coding evaluations, seconds columns and weights.
- Reason: with AI writing most code, reading and judging code and designing systems say more about a developer than
  solving algorithm puzzles; free text is enough for a first version.
- Alternatives rejected: keeping coding next to the new sections (too long an assessment); a diagram or structured
  answer form for the design (later, if free text proves too loose); deleting the old coding rows.
- Next (step 2, not started): store review and design questions in the bank so whole assessments can again be served
  instantly (`pickFull`).

**2026-12-21: Time limits can be turned off per user.**
- Decision: a "Timed assessments" switch in Settings (`AssessmentSettings.js`, `GET/PUT /api/settings`, stored on
  `User.timedAssessments`). `POST /api/assessment/start` reads it once; an untimed `StoredAssessment` has `limits`
  null, so `timing.deadline` and `timing.limits` are null, nothing is ever late, and time used is recorded uncapped.
  The page hides the countdown and never auto-advances, but still checks in every 5 minutes to keep the session.
- Reason: the app is in its test phase; the timed rules stay the default for production.
- Alternatives rejected: an app-wide flag in `application.yaml` (needs a restart and can't be changed from the UI).

**2026-12-11: The page checks in every 5 minutes during a section.**
- Decision: while a section runs, `AssessmentComponent` calls `GET /api/assessment/timing` every 5 minutes (driven
  by the countdown tick). The request keeps the HTTP session alive, and the answer re-syncs the countdown with the
  server clock. A 409 shows an error and stops the countdown; a 401 goes to sign-in.
- Reason: the session expires after 30 idle minutes, and nothing else is sent during a section, so a long section (or a
  raised limit) could lose the session, the assessment and the sign-in before its deadline.
- Alternatives rejected: a longer `server.servlet.session.timeout` alone (it would also keep abandoned sessions,
  each holding a full assessment, in memory for longer, and would need raising again whenever limits grow);
  a dedicated keep-alive endpoint with no answer (re-syncing the countdown comes free with the timing endpoint).

**2026-12-11: `assessment.time-scale` set to 0.25 for the test phase.**
- Decision: `TimeLimits` multiplies production limits by the scale (rounded to whole minutes, at least 1);
  0.25 gives 12 / 17 / 22 minutes in total. The coding prompt still asks for a problem sized for production time.
- Reason: keep test runs short while the questions stay realistic (Javadoc of `TimeLimits`).
- Alternatives rejected: lowering the limits in `Seniority` itself, or sizing the prompt to the scaled time
  (questions would become unrealistic): the first is not recorded, the second is implied by the Javadoc.
- Replaced on 2026-12-12 (see below).

**2026-12-12: 30 minutes at every level; `assessment.time-scale` back to 1.0.**
- Decision: every level gets 10 min multiple choice, 15 min coding and 5 min classic, set in `Seniority`; the scale
  is 1.0, so these are the limits that apply. The coding prompt asks for a problem for about 15 minutes.
- Reason: the user asked for these limits (30 minutes in total).

**2026-12-11: A local LLM through LM Studio with structured JSON output.** (Replaced on 2026-12-18, see the last entry.)
- Decision: `qwen2.5-coder-7b-instruct` in LM Studio via its OpenAI-compatible API; every call sends a strict JSON
  schema; one request at a time; results re-validated in Java; scores computed by formulas, not by the model.
- Reason: no data leaves the machine (README). One request at a time because parallel requests share the model's
  context and both can fail (comment in `LlmClient`). Schema plus validation because a small model otherwise returns
  malformed or incomplete output (comments in `AssessmentGenerator`).
- Alternatives rejected: a hosted model API: reason not recorded. Parallel LLM requests: rejected for the context
  reason above.

**2026-12-11: Background grading with polling.**
- Decision: submit saves the result with `PENDING` evaluations and returns at once; a single-thread executor grades coding answers (classic answers too, until 2026-12-12); the page polls `GET /api/assessment/results/{id}/evaluation`; `GradingCleanup` fails
  interrupted grading on startup.
- Reason: LLM grading takes minutes; the multiple-choice result can be shown immediately (comments in
  `GradingService`, `AssessmentController`).
- Alternatives rejected: synchronous grading inside submit; server push (WebSocket/SSE); a persistent job queue:
  reason not recorded.

**2026-12-11: Vue from a CDN without a build step.**
- Decision: Vue 3 and Vue Router 4 global builds from unpkg; components are global constants loaded by `<script>`
  tags in `index.html`; history-mode routing with `SpaController` forwarding.
- Reason not recorded.
- Alternatives rejected: a bundled frontend (Vite, npm): reason not recorded.

**2026-12-11: Temporary embedded H2 profile.**
- Decision: an `h2` profile with a file-based H2 database in PostgreSQL mode, active by default for now; the
  PostgreSQL settings stay in `application.yaml`.
- Reason: testing on a machine without PostgreSQL (comment in `application-h2.yaml`).
- Alternatives rejected: an in-memory H2 database (data would not survive restarts; the file mode is chosen for that
  reason); Docker PostgreSQL: reason not recorded.
- Temporary: remove the profile line to go back to PostgreSQL.

**2026-12-11: Hidden tests come from running the reference solution.**
- Decision: the model writes test inputs and a reference solution; expected outputs are produced by running it.
  Too few or uniform tests means AI-review-only grading.
- Reason: more reliable than outputs the model works out in its head; identical outputs would let a placeholder
  pass (comments in `AssessmentGenerator`).
- Alternatives rejected: model-written expected outputs (reason above).

**2026-12-11: The server plans question variety; topics are a fixed list.**
- Decision: `QuestionPlan` picks topics, kinds, code themes and story settings at random; topics come from
  `AssessmentSchema.TOPICS`.
- Reason: a small model left to itself writes near-identical questions; fixed topic names make grouping on Learn
  from Mistakes possible (comments in `QuestionPlan`, `AssessmentSchema`).
- Alternatives rejected: free-text topics from the model (reason above).

**2026-12-12: The classic question is varied and not scored.**
- Decision: `QuestionPlan` picks a `ClassicKind` at random (scenario, architecture, Java or opinion) and, except for
  a scenario, a subject from the kind's list. Only a scenario question has a story. The answer is saved in
  `AssessmentResult.classicAnswer` and not graded; no expected key points are generated. `CopiedText` and the
  classic score formula were removed.
- Reason: the product owner wanted a more varied last question, including opinion questions (such as on AI) that
  have no single right answer, and asked to remove its evaluation.
- Alternatives rejected: grading opinion answers against expected points (there is no right answer to check).

**2026-12-12: Leaving the page is detected, recorded and shown, not penalised.**
- Decision: during a timed section the page detects `visibilitychange` (other tab, minimised) and window `blur`
  (other window or application), warns the candidate on return and reports `left`/`back` to
  `POST /api/assessment/focus`. The server counts the leaves and measures the time away with its own clock, saves
  them in `AssessmentResult` (`timesLeft`, `secondsAway`) and returns them as `focusLoss` (since 2026-12-13 no
  longer shown on the result page). The
  level page shows the rules, and the candidate must accept them before starting.
- Reason: the user asked for a warning and a record, without automatic penalties. The focus log has its own
  session attribute so a report can never overwrite section state written by a concurrent advance or submit.
- Limits: reports come from the browser, so a candidate who blocks them is not caught; clicking the address bar
  or opening DevTools also counts as leaving; another device or a second screen cannot be detected.

**2026-12-12: OOP & Design Patterns replaced by Web & REST APIs; no opinion-based multiple-choice answers.**
- Decision: the topic `OOP & Design Patterns` in `AssessmentSchema.TOPICS` became `Web & REST APIs` (HTTP methods
  and status codes, idempotency, validation, error responses), with one code theme per level. The inheritance
  pitfalls in `CodeThemes` (overriding, overloading, constructor calls) stay as `Java Language`. The prompt now
  requires exactly one answer that is correct beyond reasonable doubt, and best practice / compare options
  questions must state the situation that makes only one answer right.
- Reason: the user found the OOP and pattern questions vague: several answers were defensible.
- Kept: saved results with the old topic stay on Learn from Mistakes as history.

**2026-12-12: Results are shown as points out of 100.**
- Decision: each multiple-choice question is worth 5 points (50) and the coding answer 50 (its 0-100 grading score
  halved, `AssessmentPoints`). The result page, the dashboard and Learn from Mistakes show points out of 100
  instead of percentages; the dashboard and Learn from Mistakes show the average over graded assessments. Topic
  scores stay percentages (they measure a topic, not an assessment). The stored 0-100 grading score is unchanged.
- Reason: the user asked for one total out of 100. A coding answer that could not be graded gives no total, so a
  grader failure does not cost the candidate 50 points.

**2026-12-13: The coding question is LeetCode-style.**
- Decision: the coding question has no story; it is an original LeetCode-style problem whose difficulty follows the
  level (junior Easy, mid Medium, senior Medium-hard) and whose algorithm pattern `CodingPatterns` picks at random.
  The candidate writes only `class Solution`. The model also writes a hidden harness that reads one parameter per
  input line with the server's `Judge` helper; `JudgeProgram` assembles harness, solution and helper into one file.
  Examples are shown in LeetCode notation (`nums = [2,7,11,15], target = 9`) with outputs from the reference run.
- Reason: the user asked for LeetCode-style problems by seniority. A fixed, tested `Judge` helper keeps the model's
  harness short and the input format uniform; the harness is never shown, so the candidate sees only the method.
- Limits: the harness is written by the model; if it or the reference fails, the answer is graded by the AI review
  alone (logged as "graded by AI review only"). Compile errors quote line numbers of the assembled file.
**2026-12-13: Two coding questions instead of the classic question; points 40/30/30.**
- Decision: the unscored classic question (and `ClassicKind`) was removed. The assessment ends with a second
  LeetCode-style coding question in its own 15-minute section (`coding2`), so it takes 40 minutes. The two problems
  get different algorithm patterns. Points: 4 per multiple-choice question (40) and up to 30 per coding answer
  (grading score x 0.3). The "Staying on the Page" card was removed from the result page; leaving the page is still
  detected, warned about and stored.
- Reason: the user asked for a second coding question in place of the classic one, 40/30/30 points and a longer
  total time.
- Limits: the model now writes two coding questions in one call, so generation takes longer and uses more of the
  6000-token answer limit. Old results keep the weights they were taken with (`AssessmentPoints.isOld`).
**2026-12-13: Multiple-choice questions are written from mistakes, checked and rewritten.**
- Decision: the multiple-choice questions and the coding questions are written in two calls. In the schema the model
  writes `answerFormat` and the `explanation` before the answers, and every wrong answer as `{mistake, answer}`.
  `MultipleChoiceChecks` applies rule checks, and `QuestionReviewer` lets the model solve the questions blind in a
  separate call; up to 4 flagged questions are rewritten. (Showing each wrong option's mistake after submitting was
  removed again on 2026-12-14 at the user's request.)
- Reason: the user saw wrong answers unrelated to the question and questions with more than one defensible answer.
  Reasoning first and a misconception per wrong answer keep the options on topic; a fresh-context review catches
  what the writing call talked itself into. Splitting the calls gives each part the full answer budget.
- Limits: about one more minute per assessment (`assessment.review.enabled: false` turns the review off). The
  reviewer is the same small model, so it misses some problems and flags some good questions; rewritten questions
  are not reviewed again.
**2026-12-14: Every multiple-choice question has a kind, and few ask what is wrong.**
- Decision: `QuestionKinds` lists the kinds of story, code and concept questions with an instruction each.
  `QuestionPlan` gives every question of a group a different kind (at most one code question and one story ask for a
  bug, a cause or a fix) and each story an opening that suits its kind; the plan text carries the instruction, and
  the story schema got a `kind` field. `MultipleChoiceChecks.kindProblems` flags a question that asks what is
  wrong although its kind does not; it is rewritten like a reviewed question but never fails the assessment.
- Reason: two of three code kinds were bug questions, the themes are pitfalls and the stories were incidents, so
  most questions asked "What is wrong with this code?" or for a cause.
- Limits: the prompt is about 200 tokens longer (SENIOR about 7,700 characters), still inside the 8192 context
  with the 6000-token answer limit.

**2026-12-13: Enum check constraints are rebuilt on startup.**
- Decision: `EnumCheckConstraints` drops and re-adds the check constraints of the enum columns
  (`answer_evaluations.type` and `status`, `assessment_results.seniority`) with the current enum values on every
  startup, after Hibernate has updated the schema.
- Reason: Hibernate writes the allowed enum values into a check constraint when it creates a table, and
  `ddl-auto: update` never changes it, so the new `SECOND_CODING` value was rejected by PostgreSQL.
- Limits: a new enum column needs an entry in `EnumCheckConstraints.COLUMNS`. A real migration tool (Flyway) would
  replace this.
**2026-12-14: 70% direct questions, near-miss wrong answers, no "why not" notes.**
- Decision: 3 story, 3 code and 4 concept questions (was 5/3/2), with two more concept kinds (API behaviour, core
  fact). Wrong answers must be near misses of the same kind and subject as the correct answer (prompt example,
  schema description); `MultipleChoiceChecks.unrelatedAnswerProblems` and the reviewer's `giveaway` flag (or two
  unrelated options) send easy-to-guess questions to a rewrite. The "why not" notes were removed from the result
  page and from `QuestionResult`.
- Reason: the user wanted more direct knowledge questions, and still saw questions with one related option and
  three off-topic ones, which anyone can answer.
- Limits: the word-overlap check is a heuristic: it misses off-topic answers that happen to share a word with the
  question and skips code questions; the reviewer is the same small model.
**2026-12-14: The second leave ends the assessment.**
- Decision: the first leave during a timed section gets a warning ("your only warning"); the second
  (`AssessmentController.MAX_LEAVES` = 2, `MAX_LEAVES` in the page) submits at once: the page waits for its
  focus report, then sends the current section's answers to `POST /api/assessment/end`, which grades everything
  like `submit` (sections not reached stay unanswered). The server records the moment of the second leave
  (`FocusLog.endedAt`), refuses `advance` afterwards and does not count answers arriving more than `GRACE` later.
- Reason: the user asked for one warning, then an automatic finish. This replaces "recorded, not penalised" from
  2026-12-12.
- Limits: as before, the leaves are reported by the browser, so blocked reports are not caught, and clicking the
  address bar or opening DevTools also counts as leaving.
- 2026-12-20 note: the leave detection is switched off in the page by `LEAVE_DETECTION_ENABLED` (top of
  `AssessmentComponent.js`, set to `false` during testing); the page sends no `/focus` or `/end` and shows no warning or
  leave rule. The backend keeps `/focus`, `/end` and the limit. Set the constant to `true` to switch it on again.
**2026-12-20: Static files are served with `Cache-Control: no-cache, must-revalidate`.** `spring.web.resources.cache.cachecontrol` is set in `application.yaml`: there is no build step, so files change without a version in the URL and the browser must revalidate every time (a 304 when unchanged).
**2026-12-15: No real companies or apps in the questions.**
- Decision: every story gets an invented company name in the plan (`RealNames.INVENTED`), the prompts forbid real
  companies, apps and brands, and `RealNames.replace` swaps any that the model still writes (Spotify, Netflix, Uber,
  Amazon, ...) for an invented name in every text of a multiple-choice question and in a coding question's title and
  description. The same real name always gets the same invented name, so a story and its answers stay consistent.
  Technologies named after a company (Amazon S3, Netflix Eureka, Google Guava, an uber-jar) are kept.
- Reason: the user saw questions set at real companies such as Spotify. Replacing costs no extra model call, unlike
  a rewrite.
- Limits: only names on the list are caught; a coding question's code and examples are left as they ran.

**2026-12-15: Untrusted code is screened and run with tighter limits; Docker is optional.**
- Decision: three layers. (1) `SourceGuard` screens candidate code and the model's reference and harness before
  compiling; a blocked candidate gets 0 tests passed with the reason, a blocked reference makes the question
  AI-review only. (2) The local sandbox runs with stricter JVM flags (stack, metaspace, one CPU, C1 only, exit on
  out-of-memory, headless). (3) `DockerSandbox` behind `code-runner.docker.enabled` (default `false`): javac stays
  in-process with `-proc:none`, each run is a container with no network, read-only file system, memory, CPU and
  process limits, no capabilities, user 65534, `--pull never`, killed by name on timeout. If Docker or the image is
  missing, the local sandbox is used. Reference and candidate get the same flags, so expected outputs stay valid.
- Reason: candidate and model code ran with file and network access on the host.
- Alternatives rejected: Java `SecurityManager` (deprecated for removal, disabled in JDK 24); compiling inside the
  container (slower, and in-process javac runs no candidate code); one long-lived shared container (state leaks
  between candidates).
- Limits: the guard is a word-level screen and has gaps; false positives (such as a class named `File`, or
  `new PrintWriter(variable)`) block honest code, but the reason is shown. Only Docker gives real isolation.

**2026-12-15: Assessments are prepared by a background job; the clock starts at `start`.**
- Decision: `GenerationJobs` runs one generation at a time on a dedicated daemon thread (queue of 4); the session
  stores only the job id. `POST /api/assessment/generation` checks the LLM first (since 2026-12-18: that the claude command starts) and fails fast with 502, then
  queues; the page polls every 2 s and calls `POST /api/assessment/start` on `DONE`, which puts the assessment in
  the session and starts the clock. Cancel is cooperative (stage callback) plus a thread interrupt. The synchronous
  `POST /api/assessment?level=` was removed. At the user's request the page stays simple: status line, elapsed
  time and Cancel; no stage checklist, no leave confirmation.
- Reason: the create request blocked for minutes with no feedback and no way to stop it.
- Alternatives rejected: SSE/WebSocket (polling already exists and 2 s is enough); writing the result into the
  session from the job thread (the request thread should own session writes, and the clock must start when the
  questions appear); a job per session without a global queue (parallel generations only interleave on the one
  model slot).

**2026-12-15: Answers of runnable code questions are checked by running the code.**
- Decision: `SnippetVerifier` runs the snippet of every code question planned as predict the output, trace a value
  or compile or run outcome (two runs, same JVM flags as grading) and compares the result with the answer key.
  Verdicts are MATCH, MISMATCH or SKIPPED; anything uncertain is SKIPPED. A MISMATCH goes into the existing rewrite;
  if the key is still wrong, a wrong answer proven right by the run is swapped in, else generation fails like any
  rule failure. The verdict per slot is returned by `improve()` for later use (question bank).
- Reason: the 7B model sometimes traces code wrongly, so the answer key was wrong; running a snippet costs about 2 s
  and no model call.
- Alternatives rejected: an extra model check (slow, same model); flagging every unequal answer (descriptive
  answers such as "It prints 3, then 4" would be flagged falsely).
- Limits: only three kinds; snippets that need context, libraries, threads, randomness, unordered collections,
  assertions or arguments are skipped, as are hedged keys and compile results our wrapping may have caused. Watch
  the INFO "Snippet check MISMATCH" log lines in the first real runs for false flags.

**2026-12-15: A textarea-based code editor and native keyboard support.**
- Decision: a small `CodeEditor` component (plain `<textarea wrap="off">` plus an `aria-hidden` line-number gutter,
  no library) replaces the raw textarea. It keeps indentation on Enter, indents and outdents selections with
  Tab/Shift+Tab, closes brackets and quotes, and edits through `document.execCommand('insertText')` so Ctrl+Z works
  (fallback `setRangeText` without undo). Esc, then Tab leaves the editor. Level cards are native radio inputs in a
  `fieldset`; multiple-choice options can be chosen with A-D or 1-4 and Enter goes on; question dots and the
  section stepper have labels and `aria-current`; 5-minute and 1-minute warnings are announced through an assertive
  live region (skipped when a section is not longer than the threshold, worded with the real minutes left).
- Reason: the Tab key trapped keyboard users in the editor (WCAG 2.1.2), the level cards were mouse-only, and the
  editor gave no help with indentation.
- Alternatives rejected: an editor library such as CodeMirror or Monaco (CDN weight, against the no-build setup);
  `role="radio"` divs with a roving tabindex (more code than native radios for the same result).
- Limits: `execCommand` is deprecated (still supported for `insertText`); long lines scroll horizontally instead of
  wrapping, so line numbers stay aligned. Checked by hand only: there is no JS test runner.

**2026-12-19: Question bank storage and a Claude usage gauge (phases A and B of `docs/question-bank-plan.md`).**
- Decision: new package `bank` with two tables for checked multiple-choice and coding questions, saved item by item
  (each in its own transaction, so one failed insert cannot abort a batch on PostgreSQL), de-duplicated by an exact
  SHA-256 of the normalized text and by a word-overlap check (>= 0.75) against the latest 300 questions of the same
  level and topic or pattern. Only counts leave the server (`GET /api/bank/stats`). `LlmClient` now runs the CLI with
  `--output-format stream-json --verbose` (`llm.usage.stream: auto`) and passes `rate_limit_event` messages to
  `UsageMonitor` (windows `five_hour`, `seven_day`; a window is forgotten when its reset time passes; a reading without
  a reset time expires after 1 h), with an estimate from `total_cost_usd` (`llm.usage.estimate-budget-usd-5h`, off by
  default) and a "no gauge" state. If stream-json gives no result with exit code 0, the same request is run once more
  in json mode and json is used from then on. `LlmUsageLimitException`, `LlmRateLimitedException` and
  `LlmNotSignedInException` tell the failures apart.
- Reason: the user wants a bank that fills itself and stops at 90% of the Claude usage; the CLI itself reports the
  account's utilization.
- Alternatives rejected: status line or `/usage` (interactive only); Anthropic's usage endpoint (needs the OAuth
  token); this app's token count as the main gauge (cannot see other Claude Code use).
- Limits: the shape of `rate_limit_event` was read from the CLI's embedded documentation, not from a live run, so the
  first real run must confirm it; the gauge is empty until the first response after a restart.
- Phases C and E (built the same day): `AssessmentGenerator.generateBatch` (one group per call, checks and blind
  review, no rewrite, returns only clean questions; review failure keeps none), `BankGenerationService` with `BankPlanner`,
  the three `/api/bank/generation` endpoints (section 5, flow in section 4.6) and `GenerationSettings.js` in Settings.
  The generator never saves inside a transaction, drops a batch that returns after a Stop or hard-stop interrupt, and
  yields to candidate generation and grading between stages. The candidate generation path does not save to the bank
  yet (needs `QuestionMeta` on `GeneratedAssessment`), and bank-built assessments (phase 7) are not built. Any signed-in
  user can start it (no admin role): `bank.generation.enabled` switches it off.

## 12. Open structural points (for the next decisions)

- **Package cycle** between `assessment` and `learning` (`LearningService` uses `GeneratedAssessment` and
  `Seniority`).
- **Duplicated topic list**: `PRACTICE_TOPICS` in `PracticeComponent.js` repeats `AssessmentSchema.TOPICS`. `GET /api/bank/stats` already returns topics with counts and could supply the list.
- **Duplicated level data**: `SENIORITY_LEVELS` in `SeniorityComponent.js` repeats labels and descriptions from
  `Seniority`; only the time limits come from the server.
- **CSRF is off for `/api/**`** while auth is cookie-based; the `SameSite=Lax` session cookie and the session id change at login make up for it. Worth a security review.
- **Open security points**: no admin role for the bank generator, no login brute-force protection, no `Secure` cookie flag, code-runner sandbox not reviewed, username enumeration on register, open registration (details in section 10).

**2026-12-18: Claude (Anthropic Messages API) replaces the local LM Studio model.**
- Decision: `LlmClient` calls `POST {llm.base-url}/v1/messages` with Spring `RestClient`; headers `x-api-key` (from env
  `ANTHROPIC_API_KEY`, no default, never in a file) and `anthropic-version: 2026-10-21`; model `claude-sonnet-5-5`
  (env `LLM_MODEL` overrides). Structured output uses the native `output_config.format` (`json_schema`); forcing a
  tool with `tool_choice` is not available on this model. `thinking: {type: between_tools}`; `temperature` is not
  sent (rejected), so `Prompt.temperature` is ignored. Schemas pass through `JsonSchemas.sanitizeForClaude`
  (unsupported keywords removed, bounds written into the description, `additionalProperties: false`). HTTP
  429/500/502/503/529 are retried up to 3 attempts (`retry-after`, else 2 s, 4 s; at most 60 s). The
  `Semaphore(1)` stays, now for rate limits and predictable cost. `checkAvailable()` only checks that a key is set.
  `llm.read-timeout` is `PT6M` (a timeout is retried once). 401/403, 429 and 5xx become `LlmException`s with a user-safe message (502 to the page).
- Reason: the user wants Claude: better question and grading quality, no local hardware or context limit.
- Consequences: prompts, candidates' code answers and the model's answers now leave the machine for Anthropic (README
  updated); every generation and grading costs money; the app needs internet and a key.
- Alternatives rejected: Anthropic Java SDK (extra dependency; `RestClient` already in use and tested); forcing a tool
  call for structured output (not available on this model); a connectivity check call in `checkAvailable` (costs
  money, and the first real call reports a bad key); parallel requests (rate limits, cost).
- Follow-up the same day: Java `MAX_*` length checks added, `temperature` removed from `Prompt`, timeout retry added.
- Open: first live run to measure duration, token use (thinking counts toward `max_tokens`) and cost.

**2026-12-18: Claude Code CLI replaces the Anthropic HTTP API (API path -> CLI path).** (Supersedes the entry above.)
- Decision: `LlmClient` starts `claude -p --output-format json --no-session-persistence --tools "" --restricted --safe-mode --setting-sources "" --strict-mcp-config --disable-slash-commands --permission-prompts none --model <llm.model> --system-prompt-file <temp file> [--json-schema <inline JSON>]`. The user prompt goes through stdin. The process runs in an empty temp folder (no project CLAUDE.md), with `CLAUDE_CODE_MAX_OUTPUT_TOKENS` from `Prompt.maxTokens` and `MAX_THINKING_TOKENS=0`; `ANTHROPIC_*_KEY`/`_TOKEN` are removed from its environment so the sign-in is used. The answer is `structured_output` of the JSON result (fallback `result`); failures are read from `is_error`, `subtype`, `api_error_status`, `stop_reason`. `ProcessCommandRunner` kills the process and its descendants at the timeout; stderr goes to a temp file. `Semaphore(1)` keeps one process at a time. A timeout is not retried (it would hold the single slot twice as long); 429/5xx up to 3 attempts, a usage-limit message is not retried; `CLAUDE_CODE_USE_BEDROCK`/`_VERTEX` and `AWS_BEARER_TOKEN_BEDROCK` are removed from the environment too. `checkAvailable()` runs `claude --version`. `temperature`, `tool_choice` and prefill cannot be set through the CLI (the model is unchanged).
- Reason: the user does not want an API key; the existing `claude` sign-in is used (pattern from the `imece` app's `ClaudeRunner`).
- Consequences: usage counts against the user's Claude account and its subscription limit instead of per-token billing; data still goes to Anthropic; the server needs `claude` installed and signed in; about 2 s extra per call; CLI version changes can break flags. `llm.base-url` and `llm.api-key` are gone.
- Alternatives rejected: the HTTP Messages API with a key (what the user wants to avoid); `--bare` (skips the login, so it needs a key); the Agent SDK (extra runtime, same login).
- Open: verify `--system-prompt-file`, `--restricted` and `--safe-mode` on the installed CLI; check by hand that thinking stays off on the long generation prompt; measure duration and quota use.

**2026-12-19: Time limits 15 min multiple choice and 20 min per coding question (55 in total).**
- Decision: every level in `Seniority` gets 15 / 20 / 20 minutes instead of 10 / 15 / 15 (40 in total); the coding prompt asks for a problem for about 20 minutes.
- Reason: the user asked for these limits. Earlier entries that name 10 / 15 minutes are history. The grading poll timeout (15 min) is unrelated.

**2026-12-19: Multiple-choice limit raised from 15 to 20 minutes (60 in total).**
- Decision: every level in `Seniority` gets 20 / 20 / 20 minutes; the coding limit is unchanged. The frontend reads the limits from `/api/assessment/time-limits`, so it needed no change.
- Reason: the user asked for it. The entry above is history.

**2026-12-19: Assessment generation runs its model calls in parallel (implemented 2026-12-19; details in `docs/parallel-generation-plan.md`).**
- Decision: the single 10-question multiple-choice call is split into three calls (3 story, 3 code, 4 concept questions,
  at most 7000 / 6400 / 5000 output tokens) that run at the same time as the coding call. Prompt, plan lines and schema
  of each call come from the existing builders with the other groups' counts at 0. The three results are merged in
  fixed group order into one `MultipleChoiceSet`; checks, snippet runs, the blind review (one call over all 10), the
  rewrite and the question order are unchanged. The coding call and its reference runs run in a worker beside the
  multiple-choice path and are joined at the end. `LlmClient` allows `llm.max-concurrent` (default 4) processes at once
  instead of one (fair FIFO; grading shares the slots, no priority). A new package-private `GenerationParts` runs the
  parts on daemon threads, fails fast (the first failure's message wins, the other parts are interrupted and their
  `claude` processes killed) and cancels everything when the job is cancelled. Only the job thread reports stages;
  `WRITING_QUESTIONS` covers the parallel writing, `WRITING_CODING` and `TESTING_CODING` are reported at the end.
  One generation job at a time stays.
- Reason: the user finds about 21 minutes too long and the usage limit is not a concern; output length decides the
  duration of a call, so shorter parallel calls and hiding the coding call behind the question path cut the wall time
  and make "cut off" and "took too long" errors rarer (smaller limits per call).
- Alternatives rejected: checks and review per group (three reviews, changes the rewrite cap and the 10-question
  context); several generation jobs in parallel (up to 8 processes, account rate limits); a priority or reserved slot
  for generation over grading (almost no gain); a set of current stages in `GenerationJob` (changes the status
  semantics for no visible gain on a one-line status); a bigger model-side batch (does not shorten a call).
- Limits and risks: more 429s and memory use with 4 CLI processes (`LLM_MAX_CONCURRENT=1` restores serial calls); each
  call sees only its own group's plan lines; the local sandbox's 4 s run timeout may fire on a loaded machine.
  Sections 3, 4.2, 8, 9 and 10 describe the implementation.

**2026-12-20: Candidate assessments are built from the question bank first (phases 1, 2 and 3 implemented and reviewed, hybrid by whole group included; plan in `docs/bank-serving-plan.md`).**
- Phase 3 notes: `AssessmentBuilder` is package-private and created by `GenerationJobs`; the subset search lives in
  `BankQuestionSource.pickGroups` with a `plannable` predicate from the builder; an infeasible subset (too many served
  questions or no plan) is skipped instead of being repaired.
- Implementation notes: servings are written per row in their own transaction (retry as update after a concurrent insert),
  then `times_used` in one bulk update; `max-seen` is enforced inside the search (pass 1 allows none served, pass 2 up to
  `max-seen`); the page shows "Prepared from the question bank." for `BANK`.
- Decision: `GenerationJobs.start` asks a `QuestionSource` (interface in `assessment`, implemented in `bank`) for a bank-only
  assessment before queueing. If the bank holds all 10 multiple-choice and 2 coding questions that satisfy the plan rules
  (ten different topics, different kinds per group, at most one what-is-wrong per group, two coding patterns, not retired),
  with at most `assessment.bank.max-seen` of them already served to this user, the job is created already `DONE` with source
  `BANK` (no queue, no model call). Selection prefers questions the user has not been served, then the least used, at random
  (`BankAssembler`, pure). Options are re-shuffled when served. A new table `bank_servings` (unique per user and question)
  records what a user was served; it and `times_used`/`last_used_at` are written when the candidate presses Start
  (`claim`), so discarded jobs burn nothing. Later phase: hybrid by whole groups (story, code, concept, coding), the missing
  groups written live with a plan that avoids the bank groups' topics. `assessment.use-bank` (default true) switches it off;
  any bank failure falls back to live generation.
- Reason: the bank was only filled, never read, so every assessment still took minutes of generation.
- Alternatives rejected: pre-generated ready assessments (old phase 7: idle model use, no gain once the bank is full);
  marking questions as seen at selection or at submit; per-question hybrid and "8 of 10" thresholds; filling gaps with
  `generateBatch` (drops flagged questions, can return too few); `assessment` importing `bank`.
- Limits: live-generated questions are still not saved into the bank; a thin bank mostly falls back to live generation.

**2026-12-20: A solution panel shows the reference solution of the coding questions after grading (implemented; `docs/solution-panel-plan.md`).**
- Decision: a snapshot of the problem text, the reference solution and a "verified" flag is saved on `answer_evaluations` (three nullable columns) when the result is recorded; `GET /api/assessment/results/{id}/solutions` (owner only, 404 otherwise, 409 while a part is `PENDING`) serves it after grading is `DONE` or `FAILED`. The page shows it in a modal opened from each evaluation card. Harness and hidden tests are never stored for this or sent.
- Reason: the session entry is gone after submit and bank rows can be retired, so only a snapshot is reliable; live and bank questions both arrive as `GeneratedAssessment.CodingQuestion`, so one path serves both. Revealing after grading gives no scoring advantage and matches the request.
- Alternatives rejected: extending the polled `evaluation` endpoint (solutions would travel every 5 s and before the user asks); reading `bank_coding_questions` (live questions are not in the bank, rows can be retired); a new table (no gain over columns on the existing row); an approach explanation from an extra model call (quota, latency) or from a new schema field (changes the bank; later, optional).
- Limits: the reference solution is consistent with the hidden tests by construction but not independently verified (the panel says so); anyone who submits can read the solutions of the bank questions they were served; no entry from past results because no results history page exists.

**2026-12-20: Three new topics (Security, Messaging & Distributed Systems, Build & DevOps), multiple choice without code.**
- Decision: appended to `AssessmentSchema.TOPICS`, which now has 14 topics: Java Language, Collections, Data Structures & Algorithms, Web & REST APIs, Exceptions, Concurrency, JVM & Performance, Testing, Databases & SQL, Spring & Hibernate, System Design, Security, Messaging & Distributed Systems, Build & DevOps. The new ones (like System Design) have no `CodeTheme`, so the plan never gives them a code-snippet question; coding questions have no topic. They appear in story and concept questions, with a short guide text per topic (`TopicGuides`) added to those plan lines (live and bank batches share `QuestionPlan.describeMultipleChoice`).
- Reason: the user asked for multiple choice only; snippets about Spring Security, Kafka or Docker cannot run in `CodeRunner`, so `SnippetVerifier` could only skip them. The exclusion needs no new mechanism because the code group draws only from themed topics. `topic` is a plain string everywhere, so no migration.
- Alternatives rejected: snippet questions skipped by the verifier (unproven answer keys); per-level guides (the plan does not hold the level); topic-weighted bank generation (new topics catch up at the normal rate; can be added if they should fill faster).
- Limits: the bank starts without these topics, so early assessments show them mostly through live generation; guide texts are not tuned against real output.

**2026-12-22: Global error handler and login hardening (commit 62bca6d).** One `ApiExceptionHandler` (`@RestControllerAdvice`) answers `LlmException` (502), an unknown session user (401) and validation errors (400) with `{"message"}`; login changes the session id when a session exists (session fixation); the session cookie is `SameSite=Lax`; time comes from the injected `Clock`; `advance` with an unknown section answers 400 (was 409); `GET /api/auth/user` removed.

**2026-12-22: A result panel shows the graded code review and design (`docs/result-panel-plan.md`).**
- Decision: new per-part endpoint `GET /api/assessment/results/{id}/review/{key}` over the snapshot already stored (`problem_json`, `details_json`, `answer`), with the line of each planted issue and the earned share computed on the server; a modal (`ResultPanel.js`) opened from each evaluation card once the part is `DONE` or `FAILED`.
- Reason: the data was already stored, so no migration; the polled `evaluation` endpoint stays small; per part, a pending part cannot lock a finished one; the 0.6 partial share stays in `GradingScores`.
- Alternatives rejected: extending `evaluation` (every 5 s poll would carry code and answers); one endpoint for both parts (409 would lock the finished one); frontend only (duplicates the score formula, not reusable by a history page); new columns or a table (nothing missing).
- Limits: older results show "not available"; no entry from past results; the inline lists on the result page remain next to the panel.

**2026-12-22: Sign-in hardening and grading prompt delimiters (security review).**
- Decision: (1) registration is validated (username 3-50 characters of letters, digits, `.`, `_`, `-`; password 8-72 characters and at most 72 UTF-8 bytes) and errors keep the `{"success": false, "message"}` body with 400; (2) login with a blank username or an empty password answers 401; (3) login removes every attribute of an existing session and then changes the session id; (4) CORS allows only `http://localhost:8090`; (5) the grading prompts put the candidate's text between `<answer-TOKEN>` (and `<code-TOKEN>` for the shown code) with a new random token per call, and `GradingService.neutralize` defuses `<answer` / `<code` tags and the token in that text.
- Reason: BCrypt only uses the first 72 bytes; an assessment, generation job or focus log left in a session must not pass to the next user of a shared browser; a fixed delimiter lets an answer close the block and write its own instructions to the grader.
- Alternatives rejected: invalidating the old session at login (the same request needs a session again to hold the new security context, and `changeSessionId()` after clearing the attributes does the job with less to go wrong); only the "treat it as data" sentence in the prompt (an answer can imitate it); refusing answers that contain tags (honest answers about HTML or XML would fail).
- Limits: still open: any signed-in user can start or stop the global bank generator (no admin role); no brute-force protection on login; the session cookie is not `Secure` (set it when served over HTTPS); the code-runner sandbox was not reviewed; register shows whether a username exists. The delimiters lower the risk of prompt injection in answers, they do not remove it; the score formula stays in Java and the verdicts are per item.

**2026-12-22: Results history on its own pages (step 2a of `docs/phase2-plan.md`).**
- Decision: `GET /api/learning/results` (list, newest first) and `GET /api/learning/results/{id}` (detail with the saved questions and the answer key) in `LearningController`, both `no-store` and owner only (404 with no body for an unknown id or another user's). New nullable column `question_attempts.options_json` keeps all four options in the order shown, written by `LearningService.record`. Pages `/results` and `/results/:id` (`ResultsHistoryComponent`, `ResultDetailComponent`) reuse the result panel and the evaluation polling instead of changing `AssessmentComponent`. The page URLs `/results/**`, `/progress`, `/practice`, `/review` are registered once in `SpaController` and `SecurityConfig`, so later steps do not touch them; `/progress`, `/practice` and `/review` have no router route yet.
- Reason: the result page of an assessment is bound to the submit response in memory, so a past result could not be reopened. A question could not be rebuilt from an attempt (only the chosen and correct text were kept); the snapshot of the options fixes that and is what spaced repetition (2d) needs. A bank-id column was not needed: the snapshot also works for live-generated questions and for a retired bank row.
- Alternatives rejected: reopening a result inside `AssessmentComponent` (it holds the live assessment state); a bank-id column on the attempt (fails for live-generated questions); a new table for the options (one nullable column is enough); sending the answer key in the list (only the detail has it).
- Limits: no backfill, so older results have `options` null and show only your answer and the correct answer (the page says so); they cannot feed spaced repetition. History loads all of a user's results in one call. The page was checked by compiling and tests only; keyboard order, the screen-reader text of the status cells and the polling were not checked in a browser. The dashboard card and the navbar link are the only entry points.

**2026-12-22: Progress page with trends computed on the fly (step 2b of `docs/phase2-plan.md`).**
- Decision: `GET /api/learning/trends` (`LearningController`, `no-store`, signed-in user only) returns a `TrendsView` built by the pure class `Trends` from three light queries (result rows, grades without text, attempt topic and outcome). No new table or column. It gives the last 30 assessments with their points and seconds, the mean seconds per section, and every topic with its accuracy, a running-accuracy series and a trend. A trend needs 8 attempts and a change of at least 15 percentage points between the last 5 attempts and the ones before (`UP`, `DOWN`, `FLAT`, else `NONE`). `AssessmentPoints` gives the points, so the weights of each generation of assessment stay in one place; `hasGradedAnswers` and `perQuestion` were added so a result without graded rows is read as 4 points per question and no phantom coding part. `LearningService.results` now reads the newest 100 ids first and then loads those results with their evaluations. The page `/progress` (`ProgressComponent`) draws inline SVG and CSS bars by hand, each with a real table in a `<details>`; series differ by marker shape and line style, and the trend is always a word. `AppNavbar` became a `<header>` with an inner `<nav aria-label="Main">`.
- Reason: the data is already stored, so nothing new needs saving; selecting only the needed columns keeps question and answer text out of the response and the memory; a running average and the 8-attempt rule keep noisy topics (one attempt per topic per assessment) from showing false trends.
- Alternatives rejected: a chart library (CDN weight, no build step); loading entities with `AssessmentPoints` on full rows (loads TEXT columns for nothing); a precomputed stats table (more state to keep in step); trend from the last two assessments only (too noisy).
- Limits: topic stats use all attempts while the charts use the last 30 assessments; the review and design lines are scaled to 30 in the frontend (hardcoded); levels are mixed on one line; `GET /api/learning` still loads all results with their TEXT columns; the results list stops at 100. The page was checked by compiling and tests only; the chart with a screen reader, keyboard order, the `<details>` tables and the header/nav change were not checked in a browser.

**2026-12-22: Practice mode over the question bank (step 2c of `docs/phase2-plan.md`).**
- Decision: package `practice` with `POST /api/practice/start` and `POST /api/practice/answer`. A start picks up to 20 multiple-choice questions of a level and topics from the bank (`PracticeBank`, `PracticeSelection`): per topic unseen first, then least served, topics taking turns, options shuffled again. No model call. The server keeps a `QuizSession` in the HTTP session (user, id, per question the correct index and explanation) and sends a `QuizView` without any key. The key of a question comes back only in the reply to its answer, once per question. Answered questions are stored as `bank_servings` rows of type `MCP`; assessments read only `MC`, so practising does not change what counts as seen there. A start is refused with 409 while an assessment is in the session, and a user may start `practice.max-starts-per-hour` (30) sessions an hour (429). The shared `QuizRunner` component takes a session and an answer URL, so the review step (2d) can reuse it. `AssessmentSchema` and `AssessmentController.SESSION_KEY` became public for this; `GET /api/learning` now sends `no-store`.
- Reason: practice shows the explanation after each answer, so the key must stay on the server until then. The bank already holds checked questions, so no generation (and no usage) is needed. A separate serving type keeps assessment freshness (`assessment.bank.max-seen`) unchanged, while the practice order still avoids repeats. The 409 stops a user from meeting assessment questions through practice.
- Alternatives rejected: sending the keys with the questions and checking in the browser (the key is readable in the network tab); one serving type for both (practice would use up the unseen questions of assessments); a database table for sessions (the HTTP session already holds the assessment, and a practice session is short); a model call per practice question (cost and wait, and the bank exists); saving practice as results (would distort points and trends).
- Limits: only starts are limited, not answers; a signed-in user can read the whole bank of a level over time, and registration is open. Sessions and the counter are in memory (a restart ends them). A practised question can later appear in an assessment. `PRACTICE_TOPICS` in the frontend repeats `AssessmentSchema.TOPICS`. Checked by compiling and tests only; keyboard, focus and screen-reader behaviour were not tried in a browser.

**2026-12-22: Spaced repetition "Review mistakes" with a Leitner schedule (step 2d of `docs/phase2-plan.md`, closes Phase 2).**
- Decision: new table `review_items` (entity `ReviewItem`): one row per user and question text, unique on (`user_id`, `content_hash`), with `attempt_id` (no foreign key), `leitner_box` 1 to 5, `due_at`, counters and a `@Version` column (`bigint default 0`). The identity is `QuestionFingerprint` (SHA-256 of the normalized scenario, code and question; the same formula as the bank's content hash, with a parity test). `LearningService.record` registers an `afterCommit` callback that calls `ReviewScheduler.afterRecord`: a wrong or unanswered question creates the item (box 1, due in 1 day) or sends it back to box 1; a correct one moves an existing item up. Gaps are 1, 3, 7, 14 and 30 days (`Leitner`, injected `Clock`). Each write runs in its own `REQUIRES_NEW` transaction; a unique-key or optimistic-lock clash is retried once, and any failure is logged and never loses the result. `GET /api/review/summary`, `POST /api/review/start` and `POST /api/review/answer` (`ReviewController`, package `practice`) build a session from the due items, longest waiting first, out of the attempt snapshots with the options shuffled again, and reuse `QuizSession`, `QuizView` and `QuizRunner` (source `REVIEW`, the shared `quizSession` attribute). The key of a question comes back only in the reply to its answer, with the box and next due time. An answer moves the item only while it is due, and a repeat gets the first result. A snapshot that cannot be rebuilt is pushed 365 days ahead. Starts are limited by `review.max-starts-per-hour` (30; a separate `StartLimiter` from practice). The page is `/review`; the navbar shows the due number and the dashboard has a "Review mistakes" card. Practice answers became idempotent in the same round (a repeat gets 200 with the first result instead of 409 "Already answered."), and the practice start checks its input before the rate limit counts it.
- Reason: wrong answers should come back until they stick, and the data (options snapshot, wrong flag) was stored by step 2a. A table is needed because a schedule is state that results and attempts do not hold. The text fingerprint finds the same question across assessments, live-generated or from the bank. After-commit and separate transactions keep the saved result safe from a bug in a side feature. The version column and the due check stop two tabs or a double click from moving one item twice. Idempotent answers make a retry after a lost reply harmless.
- Alternatives rejected: a schedule computed from attempts on every read (slow, and no place to keep the box); a foreign key from the item to the attempt (a pruned attempt would block or cascade; a missing row is skipped instead); keying items on the bank id (live-generated questions have none); writing items inside the submit transaction (a failure would lose the result); a model call to re-ask or explain (no new usage was wanted); removing an item after N correct answers (a question learned long ago could not come back); SM-2 style per-item factors (more state, no gain over five fixed boxes for now); a 409 for a repeated answer (a retry after a lost reply would show an error).
- Limits: no backfill, so only assessments finished after this step make questions due; only multiple-choice questions; the start limit and sessions are in memory; practice and review share one session attribute; two browsers share no session state (the due check and the version column protect the schedule); answers per day are not capped; an unusable snapshot is postponed a year, not deleted; a re-worded question is a new item. Checked by compiling and tests only; the review page, navbar number, dashboard card, keyboard and screen-reader behaviour were not tried in a browser.

**2026-12-22: AI-era revision planned (`docs/ai-era-plan.md`, steps S1 to S7, none built yet).**
- Decision: seven steps in this order: S1 15th topic "AI-Assisted Development" (multiple choice only); S2 the code review becomes a review of AI-generated code (same section, key `review`, type `CODE_REVIEW`, scoring unchanged; new `aiPrompt` per question and optional unscored `promptGap` per issue, new categories `API_MISUSE` and `EDGE_CASE`); S3 opt-in adaptive assessments (up to 4 of 10 slots steered to at most 5 weak topics, no model call; preference not restriction, in `QuestionPlan` and `BankAssembler`); S4 shared brake for interactive model calls (`llm.AiGate`: usage gauge, per-user rolling limits, global concurrency; `llm.PromptSafety` moved out of `GradingService`); S5 AI coach (`POST /api/coach/explain`, one call per uncached wrong answer, cached per user and question fingerprint in `coach_explanations`); S6 weekly study plan (`/api/coach/plan`, one call per user per ISO week, table `study_plans`, dashboard card, no new page); S7 mock design interviewer (`/api/interview/**`, 3 follow-ups, state in `design_interviews`, not scored). New packages `coach` and `interview`; no new page URL, so `SpaController` and `SecurityConfig` stay unchanged.
- Reason: no-model steps first and the shared brake before any feature that spends quota; interactive calls are short synchronous requests with small outputs, bounded by the gate; fixed score formulas stay untouched so old results and trends keep their meaning.
- Alternatives rejected: folding the interview into the design grade (grade would depend on a later conversation and need re-grading); a scored "prompt gap" item (changes weights and old results); filtering the bank to weak topics (bank too small); background jobs and polling for coach, plan and interview (more state than the value); a shared cross-user coach cache (explanations are personal and the per-user limit would lose meaning); caching in the HTTP session.
- Limits: the usage gauge was never verified live; per-user limits are bypassed by open registration; limits and locks are in memory; adaptive and AI-review points are not comparable with older ones.
