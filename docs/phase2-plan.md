# Phase 2: the learning loop (plan)

Status 2026-12-22: Phase 2 (2a to 2d) is **done** in code and tests; hand checks in a browser are pending (`docs/PROGRESS.md`). Owner: manager-subagent. Four small steps, each buildable, testable and approved alone:
**2a** results history, **2b** progress page (trends), **2c** practice mode, **2d** spaced repetition ("Review mistakes").
The product owner left every decision to us; the decisions are listed in section 1 and go into the Decisions log of
`docs/ARCHITECTURE.md` when each step ships (the manager does that, not the implementers).

No new libraries, no build step, no LLM call anywhere in Phase 2 (no quota use, no new data leaving the machine).

## 1. Decisions (all steps)

1. **History reopens on its own pages, not inside `AssessmentComponent`.** The result page there is bound to the
   `submit` response in memory. New route `/results` (list) and `/results/:id` (detail). The detail page reuses the
   existing endpoints `GET /api/assessment/results/{id}/evaluation` and `.../review/{key}` and the `ResultPanel`
   modal; only the multiple-choice detail needs a new endpoint.
2. **One new nullable column makes history and spaced repetition possible:** `question_attempts.options_json` (all four
   options in the order shown). Today an attempt keeps only the chosen and the correct text, so a full question cannot be
   rebuilt. Old rows have null: history shows "your answer / correct answer" only; they are **not** eligible for
   spaced repetition (we do not backfill; the plan says so in the UI text). A bank-id column was rejected: the
   snapshot is enough, works for live-generated questions, and survives a retired bank row.
3. **Trends are computed on the fly** from existing rows (no new tables). Page `/progress` (own page, linked from the
   dashboard) instead of loading the dashboard further; charts are inline SVG and CSS bars written by hand, each with a
   real `<table>` alternative.
4. **Practice does not burn the assessment "seen" record.** Practice writes `bank_servings` rows with
   `question_type = "MCP"` (the column is a plain string, so no migration). `BankQuestionSource` reads only type `MC`, so
   assessments are unaffected. Practice itself prefers questions not seen in assessments (`MC`) nor practised (`MCP`).
   Consequence accepted: a practised question may later appear in an assessment, and the candidate has seen its
   explanation. Reason: the bank is small and the app is single-user; burning `MC` would starve assessments.
5. **Practice answers do not enter `question_attempts`** (Learn from Mistakes and the dashboard stay "assessment only").
   Review-session answers update only the Leitner schedule.
6. **The answer key never goes to the browser up front.** Practice and review sessions live in the HTTP session
   (`QuizSession`, like `StoredAssessment`); the browser gets the question and the shuffled options; one answer per
   question is checked on the server, which then returns correct index and explanation. A second answer to the same
   question is 409. Honest limit: someone who starts many practice sessions and answers them all can read the bank,
   because revealing answers is the feature; the cap of 20 questions per session and the signed-in requirement are the
   only brakes.
7. **No live generation for practice.** If the bank has fewer questions than asked for, serve what exists and say so; if
   none, 409.
8. **Leitner schedule** (pure class `Leitner`, injected `Clock`): boxes 1..5 with intervals 1, 3, 7, 14, 30 days. Wrong
   or missed: box 1, due now + 1 day. Correct: box + 1 (max 5), due now + interval of the new box. Never removed.
   "Due" means `due_at <= clock.instant()`.
9. **Review items are keyed by content, not by bank id:** `SHA-256(normalize(scenario) + "\n" + normalize(code) + "\n" +
   normalize(question))`, the same formula as `bank.ContentHash.multipleChoice` but copied into `learning`
   (`QuestionFingerprint`), because `learning` must not import `bank`. The same question missed twice is one item.
10. **New package `practice`** (controller, services, `QuizSession`), because it serves questions outside an assessment
    and uses both `bank` (via a new public `bank.PracticeBank`) and `learning` (Leitner). Rejected: putting it in `bank`
    (bank is generation and serving of assessments) or `assessment` (package cycle grows).
11. **Navigation:** `AppNavbar` gets a small link row (Dashboard, Practice, Review, Results, Progress, Learn) added step
    by step; dashboard cards link too.
12. **All four page URLs are registered once, in 2a** (`SpaController` and `SecurityConfig` get `/results/**`,
    `/progress`, `/practice`, `/review`), so later steps never touch those two files. Until a step ships its component,
    the URL shows an empty app shell (router has no route), which is harmless.

Shared conventions for every new endpoint: signed in only (401 otherwise, existing handling), owner only (another
user's id answers **404 with no body**, same as `GradingController`), reads of results, answers or questions send
`Cache-Control: no-store` (`ResponseEntity.ok().cacheControl(CacheControl.noStore())`), errors are `{"message": "..."}`
(plus `code` where listed), times are ISO-8601 UTC strings (`Instant`), no entity is ever serialised directly.

## 2. Step 2a: results history

Status 2026-12-22: **done** (code and tests in; hand checks in a browser pending, see `docs/PROGRESS.md`). The pages `/results` and `/results/:id` exist.

**Purpose.** See past results and reopen them: points per part, the multiple-choice review with all options, the code
review and design panels.

**Data.** `QuestionAttempt`: add `@Column(name = "options_json", columnDefinition = "TEXT") private String optionsJson;`
(nullable), a getter, and a second constructor taking it (keep the old constructor; existing tests use it).
`LearningService.record` fills it with `json.writeValueAsString(q.options())`. No new table, no index.
Repository: `AssessmentResultRepository.findAllWithEvaluationsForUserNewestFirst(userId)` (JPQL, same fetch join as
`findAllWithEvaluationsForUser` plus `order by r.completedAt desc, r.id desc`), and
`QuestionAttemptRepository.findByResultIdOrderByQuestionNumber`-style access is unnecessary: use
`result.getAttempts()` (already ordered) inside a read-only transaction after an owner check.

**API.**

`GET /api/learning/results` -> 200, `no-store`, newest first (all rows; a user has tens):
```json
[{
  "id": 12, "level": "MID", "levelLabel": "Mid-Level", "completedAt": "2026-12-20T10:00:00Z",
  "correctCount": 7, "totalCount": 10,
  "multipleChoicePoints": 28, "multipleChoiceMaxPoints": 40,
  "parts": [{"key": "review", "status": "DONE", "points": 21, "maxPoints": 30},
            {"key": "design", "status": "PENDING", "points": null, "maxPoints": 30}],
  "totalPoints": 49, "maxPoints": 100,
  "timeUsed": {"multipleChoice": 900, "codeReview": 1100, "design": 1200}
}]
```
`parts[].key`: `review`, `design`; older rows `coding`, `coding2` (same keys the evaluation endpoint uses, see
`EvaluationView`). `points`/`totalPoints` null until graded (use `AssessmentPoints.answer(result, evaluation)` and
`AssessmentPoints.total(result)`; `maxPoints` from `AssessmentPoints.answerMax(result)` and `max(totalCount)`; for the
oldest layout 50/5-per-question the existing helpers already apply). `timeUsed` values nullable per section (older
rows). Empty list `[]` for a new user.

`GET /api/learning/results/{id}` -> 200 `no-store` with the same fields as one list item plus:
```json
"questions": [{
  "number": 1, "topic": "Concurrency", "scenario": null, "code": "…|null", "question": "…",
  "options": ["…","…","…","…"] ,
  "yourAnswer": "…|null", "correctAnswer": "…", "correct": false, "explanation": "…|null"
}]
```
`options` is null for rows saved before this step. 404 (no body) for an unknown id or another user's result. The result
is submitted by definition (it is a saved row), so showing the key is allowed. Review/design details come from the
existing endpoints; do not duplicate them here.

**Backend** (package `learning`): records `ResultSummary` (with nested `PartSummary`) and `ResultDetail` /
`QuestionDetail` in new files; `LearningService.results(username)` and `LearningService.result(username, id)`
(`Optional`, owner check by `result.getUser().getId()`); two new methods in `LearningController`
(`@GetMapping("/results")`, `@GetMapping("/results/{id}")`). Parse `optionsJson` defensively (bad JSON -> null options,
never a 500).

**Frontend.**
- `ResultsHistoryComponent.js` (global `ResultsHistoryComponent`), route `/results`: `<table>` with `<caption>`
  ("Your past assessments, newest first"): Date, Level, Multiple choice (x/10 and points), Code review, Design, Total.
  Each row has one real link/button "Open" (`router-link` to `/results/:id`) with `aria-label` containing the date and
  level. Part cells show "pending" / "could not be graded" / "21 / 30" as text (status is never colour-only). States:
  loading (spinner + text), error (alert + Try Again), empty (message + "Start an assessment" button).
- `ResultDetailComponent.js` (global `ResultDetailComponent`), route `/results/:id`: header with level, date, total
  points; part cards (code review, design) with status, points and an "Open details" button that opens
  `<result-panel>` (read `ResultPanel.js` for its props and how `AssessmentComponent` registers and uses it; the panel
  only needs `resultId` and the key); multiple-choice list in `<ol>`, each item: question (code in `<pre>`),
  options as a list marking "Your answer", "Correct answer" in text, then the explanation. When `options` is null show
  only your answer and the correct answer. While any part is `PENDING`, poll
  `GET /api/assessment/results/{id}/evaluation` every `POLL_INTERVAL_MS` (reuse the constants of `AssessmentComponent.js`;
  stop at its poll timeout and on unmount) and refresh the parts. 404 -> "Result not found" with a back link. After
  loading, move focus to the page `<h2>` (`tabindex="-1"`); closing the panel returns focus to the button that opened it
  (the panel may already do this; check).
- `AppNavbar.js`: add the link row (Dashboard, Results, Learn); `DashboardComponent.js`: a third card "Results history".
- `index.html`: two `<script>` tags after `AssessmentComponent.js` (they reuse its globals), two routes with
  `meta.requiresAuth: true`.
- `css/style.css`: only what the table and the option list need, built on the existing variables.

**Tests.** Backend: `LearningServiceTest` additions (record stores `optionsJson`; `results` newest first; points null
while pending; old-layout result gives 50-point max; `result` returns another user's id as empty), a controller test
(`LearningControllerTest`, MockMvc as `GradingControllerTest` does: 401 unauthenticated, 404 for another user, 404 unknown,
`Cache-Control: no-store`, JSON field names), a no-leak test that `GET /api/learning` still contains no question text
(existing behaviour must not change), an H2 repository test for the new query. Frontend: `node --check` on the two new
files and on `AppNavbar.js`, `DashboardComponent.js`.

**Risks.** `ddl-auto: update` adds the column (nullable, safe on both databases). The history lists the answer key for
the user's own submitted questions: intended. Old results look sparser: say so in the UI. Check by hand in a browser
(no JS test runner): keyboard order through the table, screen-reader reading of the status text.

**Tasks.**
- *backend-subagent, 2a:* create `learning/ResultSummary.java`, `learning/ResultDetail.java`; change
  `learning/QuestionAttempt.java`, `learning/LearningService.java`, `learning/LearningController.java`,
  `learning/AssessmentResultRepository.java`; **also** add `/results/**`, `/progress`, `/practice`, `/review` to
  `controller/SpaController.java` and to the `permitAll` list in `config/SecurityConfig.java` (decision 12); tests as
  above (`src/test/java/interviewer/inw/learning/*`, `controller/*`, `config/SecurityConfigTest.java` for the new
  paths). Done when `gradlew test` passes, the endpoints behave as the contract says and an old row (null options) is
  served without error.
- *frontend-subagent, 2a:* create `ResultsHistoryComponent.js`, `ResultDetailComponent.js`; change `AppNavbar.js`,
  `DashboardComponent.js`, `index.html`, `css/style.css`. Done when all `node --check` pass and each state (loading,
  error, empty, pending, old row) is handled in the template.
- Parallel: backend and frontend can start together (contract above). Nobody else touches these files.
- Afterwards: **qa-subagent** (old rows, pending parts, 404s, polling stops), **docs-subagent** (README "Results
  history", PROGRESS). Security-subagent: a quick owner-only check can wait for 2c.

## 3. Step 2b: progress page (trends)

Status 2026-12-22: **done** (code and tests in; hand checks in a browser pending, see `docs/PROGRESS.md`). The plan below is the contract as written; since then the results list (2a) returns only the newest 100, and the chart scales review and design points to 30 in the frontend (hardcoded).

**Purpose.** Show whether the user is improving: points over time, topic accuracy over time, time per section.

**Data.** None new. Everything comes from `assessment_results`, `question_attempts`, `answer_evaluations`.

**API.** `GET /api/learning/trends` -> 200 `no-store`:
```json
{
  "assessments": [{
    "resultId": 12, "completedAt": "2026-12-20T10:00:00Z", "level": "MID",
    "mcCorrect": 7, "mcTotal": 10,
    "mcPoints": 28, "reviewPoints": 21, "designPoints": 18, "totalPoints": 67,
    "seconds": {"multipleChoice": 900, "codeReview": 1100, "design": 1200}
  }],
  "averageSeconds": {"multipleChoice": 880, "codeReview": 1000, "design": 1100},
  "topics": [{
    "topic": "Concurrency", "attempts": 14, "accuracy": 57,
    "earlierAccuracy": 64, "recentAccuracy": 40, "trend": "DOWN",
    "series": [{"resultId": 3, "percent": 50}, {"resultId": 8, "percent": 56}]
  }]
}
```
- `assessments`: oldest first, last 30 only. `reviewPoints`/`designPoints`/`totalPoints` null while pending or failed,
  and for old coding results (`reviewPoints`/`designPoints` null there; `totalPoints` still given by
  `AssessmentPoints.total`). Seconds nullable per section. `averageSeconds`: mean over rows where the value is non-null,
  null when none.
- `topics`: weakest first (`accuracy` ascending, then attempts descending), all topics with at least one attempt.
  `recentAccuracy` = accuracy of the topic's last 5 attempts, `earlierAccuracy` = of the ones before; both null and
  `trend` `NONE` when the topic has fewer than 8 attempts. `trend`: `UP` when recent - earlier >= 15, `DOWN` when <=
  -15, else `FLAT`. `series`: cumulative accuracy after each assessment that contained the topic (ordered by
  completion), so the sparkline is a running average.
- Review and design progress = the `reviewPoints` / `designPoints` series of `assessments` (no separate list).

**Backend.** Package `learning`: pure `Trends` (static `build(List<AssessmentResult>, List<QuestionAttempt>)`) and record
`TrendsView`; `LearningService.trends(username)` using the two existing repository queries (no new query); one
`@GetMapping("/trends")` in `LearningController`. No `Clock` needed.

**Frontend.** `ProgressComponent.js` (global `ProgressComponent`), route `/progress`. Three sections, each with a
heading and a `<details><summary>Show data as a table</summary>` holding a real `<table>` of the same numbers:
1. *Points over time*: inline SVG line chart (x: assessments in order, y: 0-100), with `role="img"` and an `aria-label`
   with a one-sentence summary ("Total points went from 52 to 67 over 6 assessments"); markers are shapes, series are
   told apart by marker shape and a legend in text, not by colour alone. Series: total, code review points, design points
   (as share of 30, labelled), skipped when null.
2. *Topics*: table (Topic, Attempts, Accuracy, Trend as text "Improving / Declining / Steady / Not enough data" with an
   arrow character that has `aria-hidden`), with a small SVG sparkline per row that has an `aria-label` ("Running
   accuracy 50 to 57 percent").
3. *Time per section*: for the last 10 assessments, horizontal CSS bars per section with the value printed ("15 min
   20 s"), reuse `formatSeconds` from `AssessmentComponent.js`; average line in text.
States: loading, error (alert + Try Again), empty ("Finish an assessment to see your progress"), fewer than 2
assessments (show the numbers, no line). No chart library. Also `DashboardComponent.js`: one link card "Your progress";
`AppNavbar.js`: link "Progress"; `index.html`: script tag + route; `css/style.css`: chart styles from CSS variables.

**Tests.** Backend: `TrendsTest` (pure, many cases: empty, one assessment, 30-cap, fewer than 8 attempts gives NONE,
UP/DOWN/FLAT boundaries at +-15, old coding result gives null review/design points, null seconds ignored in averages,
cumulative series order), `LearningControllerTest` (401, JSON shape, `no-store`; only the user's own data: two users).
Frontend: `node --check`; hand check of the SVG with a screen reader.

**Risks.** Topic stats are noisy with ten distinct topics per assessment (one attempt per topic per assessment); that
is why trends use a running average and need 8 attempts. Points series mix levels (junior and senior are not
comparable): show the level in the table and tooltip text, do not filter. Cost: one pass over all of the user's rows,
fine for tens of results.

**Tasks.**
- *backend-subagent, 2b:* create `learning/Trends.java`, `learning/TrendsView.java`; change `learning/LearningService.java`,
  `learning/LearningController.java`; tests above. Needs 2a merged (same three files).
- *frontend-subagent, 2b:* create `ProgressComponent.js`; change `AppNavbar.js`, `DashboardComponent.js`, `index.html`,
  `css/style.css`. Needs 2a merged (same shared files).
- Parallel: backend 2b and frontend 2b together; backend 2b can also run with backend 2c (different files; see section 7).
- Afterwards: **qa-subagent** (boundary values of the trend), **docs-subagent** (batched with 2c, see 7).

## 4. Step 2c: practice mode

Status 2026-12-22: **done** (code and tests in; hand checks in a browser pending, see `docs/PROGRESS.md`). Since then a repeated answer is idempotent (200 with the first result, no 409 "Already answered."), and the input is validated before the rate limit counts a start.

**Purpose.** Practise one or several topics at a chosen level, without a timer, with the explanation right after each
answer.

**Data.** No new table or column. Practice writes `bank_servings` rows of type `MCP` (decision 4). New in `bank`:
- `BankServing.PRACTICE = "MCP"` (public constant next to `MC`).
- `BankMultipleChoiceRepository.practiceRefs(level, topics)`: JPQL `select new McRef(...) ... where q.seniority =
  :level and q.topic in :topics and q.retired = false` (same projection as `refs`).
- Public service `bank.PracticeBank`: `List<PracticeQuestion> pick(Seniority level, List<String> topics, int count,
  String username)` and `void markPracticed(String username, long questionId)`. `PracticeQuestion` is a public record
  `(long bankId, String topic, String scenario, String code, String question, List<String> options, int correctIndex,
  String explanation)` (server side only; options re-shuffled with `BankQuestionSource.toMultipleChoice`, make that method
  public or reuse via a small shared helper). Selection: per topic, order candidates by tier (neither `MC` nor `MCP`
  served first, then served, least `times_served` first) with random order inside a tier, then take round-robin across
  the topics until `count` (pure static method `PracticeSelection.select(...)` so it is testable without a database).
  `markPracticed` uses the same transaction-per-row upsert as `BankQuestionSource` (copy its small `upsert`, do not
  touch `markUsed`).

**API** (package `practice`, `PracticeController`, base `/api/practice`).

`POST /api/practice/start`
```json
{"level": "mid", "topics": ["Concurrency", "Collections"], "count": 10}
```
`topics` empty or missing = all topics; `count` 1..20 (default 10). 200 `no-store`:
```json
{
  "sessionId": "b2f1…", "level": "MID", "requested": 10, "served": 6, "shortfall": true,
  "message": "Only 6 questions are in the bank for these topics at this level.",
  "questions": [{"number": 1, "topic": "Concurrency", "scenario": null, "code": null,
                 "question": "…", "options": ["…","…","…","…"]}]
}
```
`message` null when `served == requested`. Never any `correctIndex`, `explanation` or bank id. Errors: 400 unknown level,
unknown topic (check against `AssessmentSchema.TOPICS`), `count` out of range; 409 `{"message": "The question bank has
no questions for that level and these topics yet.", "code": "EMPTY"}` when none. Starting replaces the session's
previous `QuizSession`.

`POST /api/practice/answer`
```json
{"sessionId": "b2f1…", "number": 1, "answer": 2}
```
200 `no-store`: `{"number": 1, "correct": true, "correctOptionIndex": 2, "explanation": "…", "answeredCount": 1, "totalCount": 6}`.
Errors: 400 `answer` not 0..3 or `number` not in 1..total; 409 no active session or a different `sessionId`
("This practice session was replaced. Start a new one."), or the question was already answered ("Already answered.").
Side effect: `PracticeBank.markPracticed` for that question (only answered questions count as practised).

Topic counts for the setup form come from the existing `GET /api/bank/stats` (`levels[].topics[]`, retired excluded);
no new endpoint.

**Backend.** New package `practice`: `PracticeController`, `PracticeService`, `QuizSession` (record held in the HTTP
session under attribute `quizSession`: id, source `PRACTICE`, list of items with `{number, bankId, correctIndex,
explanation, answered}`; a small `Serializable` class like `StoredAssessment`), `QuizView`/`QuizQuestionView`/
`QuizAnswerResult` records (shared with 2d, so name them neutrally). Level parsing: reuse `Seniority` lookup used by
`GenerationController` (read it). Login already clears session attributes; add `quizSession` to the list cleared at
login in `AuthController` (the only edit outside new files; check how it enumerates attributes first, and if it clears all
attributes nothing is needed).

**Frontend.**
- `QuizRunner.js` (global `QuizRunner`, local component, props `session` (the start response), `answerUrl`; emits
  `done` with `{correct, total, wrongTopics}`), written so 2d reuses it unchanged. One question at a time; options are a
  native radio group in a `fieldset` with the question as `legend`; "Check answer" button (disabled until an option is
  chosen; Enter on a focused radio submits; reuse the A-D / 1-4 shortcuts only if `AssessmentComponent`'s handler can be
  copied without side effects, otherwise skip them). After the answer: options become read-only, the chosen and the
  correct option get text labels ("Your answer", "Correct answer") plus an icon, the explanation appears in a
  `role="status"` / `aria-live="polite"` region and focus moves to the result heading (`tabindex="-1"`); "Next question"
  button receives focus order next; last question -> "Finish". 409 on answer -> error with "Start again". Progress text
  "Question 3 of 6", never colour only. Done screen: score, list of missed topics, buttons "Practise again" and "Back".
- `PracticeComponent.js` (global `PracticeComponent`), route `/practice`: setup (level as radio `fieldset` using
  `SENIORITY_LEVELS`; topics as a checkbox `fieldset` with the bank count after each name from `/api/bank/stats` and
  topics with 0 disabled, plus "All topics"; count `<select>` 5/10/15/20), "Start practice" button; states: loading stats,
  error, starting (spinner), shortfall notice (the `message`, `role="status"`) above the first question, EMPTY (409
  message with a link to Settings -> Generation text "Fill the bank first"), then `<quiz-runner>`. Pre-select topics
  from `?topic=` in the URL (the Learn page can link weak topics later).
- `AppNavbar.js` link "Practice"; `DashboardComponent.js` card "Practice"; `index.html` script tags (`QuizRunner.js`
  before `PracticeComponent.js`) and route; `css/style.css`.

**Tests.** Backend: `PracticeSelectionTest` (pure: unseen first, round-robin across topics, count cap, fewer than asked,
empty, stable with random seed), `PracticeServiceTest` (shortfall flag and message, EMPTY, wrong level/topic/count,
second answer 409, replaced session 409, index range 400, `markPracticed` only for answered), `PracticeControllerTest`
(MockMvc: 401, `no-store`), **`PracticeNoLeakTest`** in the style of `AssessmentViewNoLeakTest`: the serialised start
response contains no `correct`, `explanation` or `bankId` field and no correct-answer text outside the options, and the
bank question's explanation string does not appear anywhere in it; and a test that practice rows do not change what
`BankQuestionSource` considers served (`servedIds(userId, "MC")` stays empty). Frontend: `node --check`.

**Risks.** (1) Thin bank, above all for the three newest topics: the form must show counts, and **content-subagent**
or the Settings generator should top the bank up before this is declared useful (no code task). (2) Harvesting by
repeated sessions (decision 6): accepted for a local app. (3) Session size: 20 questions with explanations in the session
is small. (4) A practised question can appear in a later assessment (decision 4).

**Tasks.**
- *backend-subagent, 2c:* create `practice/PracticeController.java`, `practice/PracticeService.java`,
  `practice/QuizSession.java`, `practice/QuizView.java` (with the question and answer-result records),
  `bank/PracticeBank.java`, `bank/PracticeQuestion.java`, `bank/PracticeSelection.java`; change
  `bank/BankMultipleChoiceRepository.java` (`practiceRefs`), `bank/BankServing.java` (constant),
  `bank/BankQuestionSource.java` (visibility of `toMultipleChoice` only), possibly `controller/AuthController.java`
  (see above); tests above under `src/test/java/interviewer/inw/practice/` and `.../bank/`. Done when `gradlew test`
  passes and the no-leak test is in.
- *frontend-subagent, 2c:* create `QuizRunner.js`, `PracticeComponent.js`; change `AppNavbar.js`,
  `DashboardComponent.js`, `index.html`, `css/style.css`. Done when `node --check` passes and every state is handled.
- Parallel: backend and frontend together; backend 2c may run with backend 2b and frontend 2c after frontend 2b (shared
  files, see section 7).
- Afterwards: **security-subagent** (no-leak, session handling, answer harvesting, owner/session binding, input
  validation), **qa-subagent** (shortfall, EMPTY, replaced session, keyboard-only run through a session), **docs-subagent**.

## 5. Step 2d: spaced repetition ("Review mistakes")

Status 2026-12-22: **done** (code and tests in; hand checks in a browser pending, see `docs/PROGRESS.md`). The plan below is the contract as written.

**Purpose.** Bring wrong and missed multiple-choice questions back on a schedule until they stick, and show how many are
due.

**Data.** New table `review_items`, entity `learning.ReviewItem`:

| Column | Type | Notes |
|---|---|---|
| `id` | bigint identity | |
| `user_id` | bigint not null | FK `fk_review_items_user` -> `users` |
| `content_hash` | varchar(64) not null | `QuestionFingerprint` |
| `attempt_id` | bigint not null | latest `question_attempts` row of this question; no FK (keeps the snapshot even if rows are ever pruned; the code tolerates a missing row by skipping the item) |
| `leitner_box` | int not null | 1..5 |
| `due_at` | timestamp not null | |
| `last_reviewed_at` | timestamp null | |
| `times_correct`, `times_wrong` | int not null default 0 | |
| `created_at` | timestamp not null | |

Constraints and indexes: `@UniqueConstraint(name = "uk_review_items_user_hash", columnNames = {"user_id",
"content_hash"})`, `@Index(name = "idx_review_items_user_due", columnList = "user_id, due_at")`. (Names under 63 characters;
no reserved word: the column is `leitner_box`, not `box` or `interval`.) New table, so `ddl-auto: update` creates it; no
enum column, so nothing for `EnumCheckConstraints`.

**When items change.**
- In `LearningService.record` (same transaction), after the attempts are built, for every attempt that has
  `optionsJson` != null: look up the item by (user, hash). Wrong or unanswered: create (box 1, due now + 1 day) or reset
  (box 1, due now + 1 day, `attempt_id` = this attempt, `times_wrong`++). Correct and an item exists: advance
  (`Leitner.afterCorrect`). Correct and no item: nothing. (The attempt id exists only after save: do this with the
  saved `AssessmentResult`'s attempts, so call a new `ReviewScheduler.afterRecord(user, savedResult)` after `save`.)
- In a review session on each answer (`ReviewSessionService`), same rules (correct: advance; wrong: box 1).
- Old attempts (before 2a, null options) never create items; documented in the UI text of the Review page.

**Pure helpers** (package `learning`): `QuestionFingerprint.of(scenario, code, question)`, `Leitner` (static
`afterCorrect(int box, Instant now) -> Step{box, dueAt}`, `afterWrong(Instant now)`, `intervalDays(box)`), `ReviewItem`,
`ReviewItemRepository` (`findByUserIdAndContentHash`, `countByUserIdAndDueAtLessThanEqual`, due list ordered by `due_at`
asc limited via `Pageable`, count per box).

**API.**

`GET /api/review/summary` -> 200 `no-store`: `{"dueCount": 4, "totalCount": 11, "nextDueAt": "2026-12-23T10:00:00Z",
"boxes": [3, 4, 2, 1, 1]}` (`nextDueAt` null when none; `boxes` always five numbers). Zero items is a normal `0`, not an
error. Used by the dashboard.

`POST /api/review/start` body `{"count": 10}` (optional, 1..20, default 10) -> 200 `no-store`, same shape as practice
start with `"source": "REVIEW"` (`sessionId`, `requested`, `served`, `shortfall`, `message`, `questions[]`; again no
index, explanation or ids). Due items oldest first; each question is rebuilt from the attempt snapshot (`options_json`
parsed, options re-shuffled, correct answer found by text equality with `correct_answer`; if the correct text is not among
the options or the JSON is bad, the item is skipped and logged at WARN). 409 `{"message": "Nothing is due for review right
now.", "code": "NOTHING_DUE"}` when none are served. Starting replaces the session's `quizSession`.

`POST /api/review/answer` `{"sessionId", "number", "answer"}` -> 200: `{"number", "correct", "correctOptionIndex",
"explanation", "answeredCount", "totalCount", "box": 3, "nextDueAt": "…"}`; errors exactly as practice answer (400/409).
Updates the item through `Leitner` with the injected `Clock`.

**Backend.** `learning`: `ReviewItem`, `ReviewItemRepository`, `Leitner`, `QuestionFingerprint`, `ReviewScheduler`
(upsert; used by `LearningService.record`), `ReviewSummary` record, `LearningService.reviewSummary(username)`.
`practice`: `ReviewController` (`/api/review`), `ReviewSessionService` (builds the `QuizSession` from the due items; answer
checks as practice, then calls `ReviewScheduler`). `QuizSession` gets an optional per-item `reviewItemId`.
`LearningController` serves `GET /api/review/summary`? No: keep it in `practice/ReviewController` (one controller for
`/api/review/**`).

**Frontend.** `ReviewComponent.js` (global `ReviewComponent`), route `/review`: top shows the summary ("4 questions are
due", the five box counts as a text list "Box 1: 3, Box 2: 4, ..." and the next due date); "Start review" button
(disabled with explanation text when nothing is due; "Nothing is due. Next review: <date>" or "Complete an assessment
first. Mistakes are collected from assessments you finish from now on."); then `<quiz-runner answer-url="/api/review/answer">`
unchanged from 2c; the runner's done screen is shown with "Back to review". `DashboardComponent.js`: card "Review
mistakes" with "N due" (fetch `/api/review/summary` next to `/api/learning`; failure shows the card without a number,
not an error banner). `AppNavbar.js` link "Review" (with the due count in text if easy: "Review (4)", `aria-label`
"Review, 4 due"); `index.html`; `css/style.css`. Count label wording: "due", not "due today".

**Tests.** Backend: `LeitnerTest` (all boxes, cap at 5, wrong resets, interval days, uses given `Instant`),
`QuestionFingerprintTest` (case and whitespace insensitive; same as `bank.ContentHash` for the same text: add a test in
`bank` that compares both, so they cannot drift), `ReviewSchedulerTest` + repository test on H2 (create, reset, advance,
unique key respected, attempts without options ignored, correct without item creates nothing),
`LearningServiceTest` (`record` creates items only for wrong/unanswered with options), `ReviewSessionServiceTest` (due only,
oldest first, count cap, NOTHING_DUE, broken snapshot skipped, second answer 409, replaced session 409, Leitner updated
once per question, clock moved with a fixed `Clock`), `ReviewControllerTest` (401, `no-store`, owner isolation with two
users: user B never sees or answers user A's items), **`ReviewNoLeakTest`** (start response has no index, explanation,
item id or attempt id). Frontend: `node --check`.

**Risks.** (1) New table on both databases: check the DDL on H2 and, when PostgreSQL is used, the constraint names.
(2) No backfill, so the feature starts empty and fills as assessments are submitted (the UI says so). (3) A question later
retired from the bank can still be reviewed (snapshot); a flag/retire feature belongs to Phase 3. (4) `record` now does a
few more reads and writes per submit (at most 10 lookups), inside the existing transaction. (5) Items and their snapshot
text are readable by whoever reads the database, like the rest of the results.

**Tasks.**
- *backend-subagent, 2d:* create `learning/ReviewItem.java`, `ReviewItemRepository.java`, `Leitner.java`,
  `QuestionFingerprint.java`, `ReviewScheduler.java`, `ReviewSummary.java`; `practice/ReviewController.java`,
  `practice/ReviewSessionService.java`; change `learning/LearningService.java` (record), `practice/QuizSession.java`;
  tests above. Needs 2a (options_json) and 2c (`QuizSession`, views) merged. Done when `gradlew test` passes.
- *frontend-subagent, 2d:* create `ReviewComponent.js`; change `DashboardComponent.js`, `AppNavbar.js`, `index.html`,
  `css/style.css`. Needs 2c's `QuizRunner.js`. Done when `node --check` passes.
- Parallel: backend and frontend together.
- Afterwards: **security-subagent** (owner isolation across users, no-leak), **qa-subagent** (schedule over several
  fixed-clock days, restart, reset after a second mistake), **docs-subagent**.

## 6. Which agent when

| Agent | When |
|---|---|
| backend-subagent, frontend-subagent | every step, as listed |
| qa-subagent | after 2a, 2b (trend boundaries), 2c, 2d; always with the written contract in hand, in a read-only/test-writing role |
| security-subagent | after 2c and after 2d (answer secrecy, session binding, owner-only, input validation); a short owner-only check of 2a rides along with 2c |
| content-subagent | before 2c is called done: bank volume per level and topic (Settings -> Generation, three new topics are thin) and the wording of the canned messages; no code task |
| docs-subagent | README and `docs/PROGRESS.md` once per step (2b may be batched with 2c). The manager updates `docs/ARCHITECTURE.md` (sections 3-7, 10, Decisions) after each approved step |

## 7. Order and parallel work

```
2a  BE+FE together                      (adds options_json, history pages, registers all page URLs)
 |
 +-- 2b BE  ||  2b FE (after 2a FE)  ||  2c BE      (three different file sets)
 |
 2c FE (after 2b FE: shared index.html, AppNavbar.js, DashboardComponent.js, style.css)
 |
 2d BE (after 2c BE) || 2d FE (after 2c FE)
```
Rules that keep two agents off the same file:
- Frontend steps are serial: 2a, 2b, 2c, 2d (they share `index.html`, `AppNavbar.js`, `DashboardComponent.js`,
  `style.css`). Each step has one frontend task at a time.
- Backend: `LearningService.java` / `LearningController.java` are touched by 2a, 2b, 2d, so those are serial; 2c backend
  works only in `practice/` and `bank/` and can overlap 2b backend.
- `SpaController.java` and `SecurityConfig.java` are edited once, in 2a.
- Each step is approved by the manager (and tests green) before the next step that depends on it starts. The user
  runs the app; agents verify by compiling and running tests only, no dev server.

Approximate sizes: 2a medium, 2b small-medium, 2c medium, 2d medium-large (the only new table).

## 8. Assumptions to verify while implementing

- `Seniority` has a display label (the bank stats already show `levelLabel`); reuse the same method.
- `ResultPanel` takes the result id and the key as props and `AssessmentComponent` registers it as `result-panel`.
- `AuthController` login clears session attributes generically (ARCHITECTURE 4.1 says "every attribute"); if so,
  `quizSession` needs no change.
- `AssessmentComponent.js` exposes `formatSeconds` and the poll constants as globals (ARCHITECTURE section 7 says so).
- No existing test constructs `QuestionAttempt` with a signature that a new overload would make ambiguous.

## 9. Not in Phase 2

Backfilling old attempts into review items (possible later by matching `content_hash` to bank rows), practice answers
feeding Learn from Mistakes, question flagging/retiring from the history, export of history (Phase 4), follow-up
questions (Phase 3), a library-based chart, an admin role for the bank generator.
