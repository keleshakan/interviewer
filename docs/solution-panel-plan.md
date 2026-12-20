# Solution panel for the coding questions (plan, 2026-12-20)

Request: after the evaluation, the candidate can open a panel (by a button) that shows the solution of the code
questions.

## 0. Assumptions (confirm with the product owner)

1. "Code questions" = the two coding questions (`CODING`, `SECOND_CODING`). The code-snippet multiple-choice
   questions already show their explanation after submit (Review Answers) and are not touched.
2. The panel shows the model-written reference solution. There is no written explanation of the approach today and
   none is added (see 1). Adding one is a later, separate decision.
3. "After the evaluation" = per coding answer, once its grading is no longer `PENDING` (`DONE` or `FAILED`).
4. Only on the result page right after submitting. There is no history of results today (Learn from Mistakes is by
   topic only, and a refresh of the result page loses it because the session entry is gone), so there is no way in
   from past results. The endpoint is built so a future history page can use it.
5. Other users of the same bank question can obtain its solution by submitting an empty assessment. Accepted: the
   bank is a quiz pool, not an exam; a candidate who is served a question again (`assessment.bank.max-seen`) may
   already know the solution. Product owner may later want "never reveal bank questions" (then reveal only for
   live-generated ones); not done now.

## 1. What the panel shows (per coding question)

Stacked sections in a modal, top to bottom, with one tab-less scroll:

1. Problem: title, difficulty chip, description, examples (they are public already), constraints.
2. Result line: "Tests passed: X / Y" (only when `testsTotal` is set) and the status ("Not graded" for `FAILED`).
3. Your solution (read-only `CodeEditor`, line numbers) and Reference solution (read-only `CodeEditor`) side by side
   from 900 px wide, stacked below that. A "Copy" button on the reference code.
4. A fixed honest note: "Model-written reference solution, one of many valid approaches. Yours may be correct
   even if it looks different."

Not shown: harness, hidden test inputs and expected outputs, compiler output, any explanation of the approach.

Explanation of approach/complexity: the data does not exist (`GeneratedAssessment.CodingQuestion` has no such field;
the coding schema asks only for the reference solution). Adding it would change `AssessmentSchema.coding`, the
bank's `CodingItem`/`BankCodingQuestion` and the generator prompts, and bank rows already stored would lack it. Out
of scope; if wanted later: one optional `approach` string in the coding schema, nullable columns, panel hides the
block when null. Rejected: an extra model call at view time (quota, minutes of latency, one more failure mode).

Reference solution "guaranteed correct"? No. At generation time `AssessmentGenerator.toCodingQuestion` compiles and
runs the reference with the harness on every test input; the tests' expected outputs are what it printed. So it is
consistent with the hidden tests by construction, and it compiled and ran, but nobody checked it against an
independent oracle. Bank questions always have at least 3 tests. When a live question has no tests (reference
missing, did not compile, blocked by `SourceGuard`, fewer than 3 usable tests or fewer than 2 distinct outputs),
the reference was either never run or not trusted: store `solutionVerified = false` and the panel shows "This
solution was not checked by running it." If `referenceSolution` is null/blank the panel shows "No reference
solution is available for this question." and the rest of the panel still works.

## 2. When it may be revealed (security)

- Server rule, in one place (`GradingService.solutions`): the result exists, belongs to the signed-in user (else
  404, same as `evaluation`), and every coding evaluation that is shown is not `PENDING` (else 409 with a message).
  Reference solutions are never in `AssessmentView`/`CodingQuestionView`, the in-progress session or any endpoint
  that works while an assessment is open. The endpoint reads only the database, never the session, so it cannot
  leak an in-progress assessment; a new assessment in progress does not change what an old result shows.
- Why submit alone is not enough but grading done is fine: grading already has the candidate's code stored, so
  revealing after grading gives no scoring advantage, and it matches the request ("after the evaluation").
  `FAILED` also unlocks (a grader failure must not hide the solution). `PENDING` stays locked.
- The snapshot is separate from the hidden material: only problem text and reference solution are persisted for
  display. Harness and tests are not persisted (unchanged, still memory only). The response record has no field that
  could carry them.
- Response header `Cache-Control: no-store` (the answer holds the user's code and a solution).
- Honest labelling: see section 1.

## 3. Data

Decision: persist a display snapshot on `AnswerEvaluation` at record time. New nullable columns on
`answer_evaluations` (Hibernate `ddl-auto: update` adds them; old rows get NULL; works on H2 and PostgreSQL):

| Column | Java field | Type | Content |
|---|---|---|---|
| `problem_json` | `problemJson` | `TEXT` | JSON `{title, difficulty, description, examples:[{input,output}], constraints}` from the `CodingQuestion` (public data only) |
| `reference_solution` | `referenceSolution` | `TEXT` | `CodingQuestion.referenceSolution()` as is (may be null) |
| `solution_verified` | `solutionVerified` | `Boolean` | `!testCases().isEmpty()` at record time; null in old rows |

Why on `AnswerEvaluation` and not a new table: it is one row per coding answer already, queried together with the
grade, has the owner check via `result`, and needs no new repository. Size: a few KB per row, two rows per result.
No enum column is added, so `EnumCheckConstraints` needs no entry.

How it is filled: `AssessmentController.finish` already has `assessment.codingQuestions()`. Change
`LearningService.record(...)` to take `List<GeneratedAssessment.CodingQuestion> codingQuestions` in addition to
`codingAnswers` (same order). For each index it builds the snapshot (Jackson `ObjectMapper`, no `bank` import) and
calls `AnswerEvaluation.attachSolution(problemJson, referenceSolution, verified)`. If a question is missing for an
index (list shorter), skip it (columns stay null). Written in the same transaction as the result, before grading
starts, so the snapshot exists even if grading fails or the server restarts.

Live and bank questions: both reach `finish` as `GeneratedAssessment.CodingQuestion` (bank rows are mapped by
`BankQuestionSource`), so one code path covers both; nothing reads `bank_coding_questions` here. This also means
the panel keeps working when a bank row is retired.

Relation to `docs/feature-plan.md` "retry grading": retry would need harness and tests, which must not sit in a
table that feeds a user-facing view. When that is built, add its own table (`coding_question_snapshots`:
result id, index, harness, tests JSON) and leave these three columns as they are. Do not add harness or tests to
`answer_evaluations`.

Old rows: `problem_json` null means "not available for this older result": the panel then shows only "Your
solution" (the stored `answer`) and the note "The solution was not saved for this older result."

## 4. API

New endpoint in the existing `GradingController` (base `/api/assessment/results`), logic in `GradingService`:

`GET /api/assessment/results/{id}/solutions`, signed in, owner only. No change to `SecurityConfig` (it is under
`/api/**`, authenticated by default) and none to `SpaController` (no new page route).

200:
```json
{
  "solutions": [
    {
      "key": "coding",
      "status": "DONE",
      "available": true,
      "problem": {
        "title": "string", "difficulty": "Easy|Medium|Hard|...", "description": "string",
        "examples": [{"input": "string", "output": "string"}],
        "constraints": "string"
      },
      "yourCode": "string",
      "referenceSolution": "string or null",
      "verified": true,
      "testsPassed": 5,
      "testsTotal": 6
    },
    { "key": "coding2", "...": "same shape" }
  ]
}
```
- `key` is `coding` for `CODING`, `coding2` for `SECOND_CODING` (matches `evaluationParts` in the page); list in
  question order, same selection as `evaluation` (`AssessmentPoints.CODING_TYPES`), so old results give one entry.
- `available` is false when the row has no snapshot (`problem_json` null): then `problem`, `referenceSolution`
  are null and `verified` false. `yourCode` is always the stored answer (empty string if null).
- `testsPassed`/`testsTotal` nullable as in `EvaluationView.Part`.
- Errors, all `{"message": "..."}`: 401 not signed in, 404 unknown id or another user's result, 409 when any
  listed evaluation is `PENDING` ("The code is still being graded. The solutions open when grading is finished.").
- New records `grading/SolutionsView` (with nested `Solution`, `Problem`, `Example`), package `grading`, built only
  from the three snapshot columns plus status, answer and test counts.

Rejected: extending `GET .../evaluation` (it is polled every 5 s, would send solutions to the browser early and
repeat the code each poll); a per-question path (one request fills both cards, the panel opens on one of them).

Learn from Mistakes: no entry point today (no results list, `LearningOverview` carries no result ids and deliberately
no question text). Future: a "Past assessments" list could link to the same endpoint. Not in this feature.

## 5. Frontend

- Where: in each coding card of the result section of `AssessmentComponent.js` (`evaluation-card`), a secondary
  button "View solution", shown when `part.state` is `done` or `failed` (not while `pending`/`slow`). No extra
  top-level button; two cards, two buttons, keeps it simple. The button opens the panel on that question.
- Panel: new component `js/components/SolutionPanel.js` (global `const SolutionPanel`), used as `<solution-panel>`
  registered in `AssessmentComponent.components`; it is loaded before `AssessmentComponent.js` in `index.html`
  (after `CodeEditor.js`, which it uses). Props: `resultId`, `initialKey` (`coding`/`coding2`), emits `close`.
  Modal dialog (same pattern as the existing `.focus-warning-backdrop` / `.focus-warning`): `role="dialog"`,
  `aria-modal="true"`, `aria-labelledby` on the title (`Solution: <problem title>`), focus moves to the close
  button on open and back to the opening button on close, Esc closes, click on the backdrop closes, Tab is kept
  inside the dialog (simple first/last wrap), body scroll not locked. Do not use a route.
- Switching between Coding 1 and Coding 2 inside the panel: two buttons (a `role="group"` with `aria-pressed`)
  in the header, so the candidate need not close it. Both solutions come from one request.
- Data: on mount `fetch('/api/assessment/results/' + resultId + '/solutions')` (same fetch/401 conventions as the
  page: 401 clears `localStorage` and goes to `/login`). Cached by the parent per result id so reopening does not
  refetch (parent keeps `solutions` in data, reset where `evaluation` is reset in `AssessmentComponent`).
- States: loading ("Loading the solution..." with `spinner spinner-sm`, `aria-live="polite"`); error (message from
  `{message}`, "Could not load the solution." fallback, with a Try again button); 409 shown as the server's
  message; `available === false` per section 3; `referenceSolution` null per section 1.
- Code display: `<code-editor :model-value="..." readonly>` for both blocks (the component's read-only mode
  intercepts no keys; it must use `aria-label`s "Your solution" / "Reference solution" via the existing `id` and a
  visible `<label>`/heading; check how `CodeEditor` exposes `id`/`describedby` and use them). Copy button uses
  `navigator.clipboard.writeText` with a visually hidden `aria-live` "Copied" confirmation and a silent failure
  fallback (text stays selectable). Check that the document-level shortcut handler of `AssessmentComponent` (A-D,
  1-4, Enter) ignores key presses while the panel is open, as it does for the focus-warning dialog; fix if not.
- Styles: add to `css/style.css` only, with existing CSS variables: `.solution-backdrop`, `.solution-dialog`
  (max-width about 1100 px, max-height 90vh, inner scroll), `.solution-columns` (grid, two columns from 900 px),
  `.solution-note`. Reuse `.difficulty-chip`, `.example-block`, `.prewrap`, `.btn`.

## 6. Tests

Backend (JUnit, same style as `GradingServiceTest` and `AssessmentControllerTest`):
- `GradingServiceTest` / new `SolutionsTest` in `grading`: owner gets two entries in order with problem, own code,
  reference, `verified`; other user gets empty (404 at the controller); unknown id empty; any `PENDING` evaluation
  gives the "not ready" outcome (409); `FAILED` is allowed; old row with null columns gives `available=false`,
  null problem and reference, own code kept; a result with one `CODING` evaluation (and a `CLASSIC` row, ignored)
  gives one entry; question without tests gives `verified=false`; null reference gives `referenceSolution=null`.
- Controller test (MockMvc, as in the existing controller tests): 401 without a session, 404, 409, 200, header
  `Cache-Control: no-store`.
- No-leak test: serialise a `SolutionsView` built from a question with harness text "HARNESS_SECRET_MARKER" and a
  test input/expected output "TEST_INPUT_MARKER"/"TEST_OUTPUT_MARKER"; assert none of the markers and none of the
  words `harness`, `testCases`, `expectedOutput` is in the JSON.
- `LearningService.record` test (new `learning/LearningServiceRecordTest` or the existing style): snapshot columns
  are filled for both evaluations from the given questions, `verified` follows the tests, shorter question list
  leaves nulls, problem JSON contains no harness or tests.
- Existing `AssessmentControllerTest`: the submit flow still passes; assert `AssessmentView`/`CodingQuestionView`
  JSON still has no `referenceSolution`.
- Hand check (not automated): after a real submit, the `evaluation` JSON stays free of solutions; panel opens only
  after the card is done.

Frontend: `node --check` on `SolutionPanel.js` and `AssessmentComponent.js`; manual run by the user (the dev
server is the user's; verify by compiling and reading the code). Manual list: button hidden while pending; Esc
closes and focus returns; Tab stays inside; both languages of states (loading, error, 409, old result); narrow
window stacks the columns; copy works.

## 7. Phases and tasks

Order: phase 1 (backend) first, because the frontend builds to its JSON. Phase 2 can start from the contract in
section 4 with a stub response at once (it needs no backend code to be written), but it is only testable after
phase 1. No two agents edit the same file.

### Phase 1: backend-subagent

Files to change or create (only these):
- `src/main/java/interviewer/inw/learning/AnswerEvaluation.java`: the three nullable columns (section 3), getters,
  `attachSolution(String problemJson, String referenceSolution, Boolean verified)`.
- `src/main/java/interviewer/inw/learning/LearningService.java`: `record(...)` takes
  `List<GeneratedAssessment.CodingQuestion> codingQuestions` after `codingAnswers`; builds the snapshot with a
  Jackson `ObjectMapper` (inject or `new ObjectMapper()`; a private record `ProblemSnapshot` with title, difficulty,
  description, examples, constraints; never harness or tests); calls `attachSolution`. Update all callers.
- `src/main/java/interviewer/inw/assessment/AssessmentController.java`: `finish` passes
  `assessment.codingQuestions()` to `learningService.record`. Nothing else changes; do not add the solution to any
  view.
- `src/main/java/interviewer/inw/grading/SolutionsView.java` (new record, section 4).
- `src/main/java/interviewer/inw/grading/GradingService.java`: `solutions(Long resultId, String username)` in a
  `@Transactional(readOnly = true)` method returning `Optional<SolutionsView>` (empty for unknown or other user's
  result), throwing a small package-private/public `SolutionsNotReadyException` (new file in `grading`) when a
  listed evaluation is `PENDING`.
- `src/main/java/interviewer/inw/grading/GradingController.java`: the `GET /{id}/solutions` mapping; 404 on empty,
  `Cache-Control: no-store` on 200; `@ExceptionHandler(SolutionsNotReadyException.class)` returns 409
  `{"message": ...}`.
- Tests listed in section 6 (new files under `src/test/java/interviewer/inw/grading/` and `.../learning/`, plus an
  assertion in the existing controller test of the assessment flow if cheap).
- Do not touch `SecurityConfig`, `SpaController`, `EvaluationView`, the generator or the bank.

Done when: `gradlew test` for the affected classes passes (the user's dev server is not started; compile and run
tests only), old rows with null columns work, and the JSON contains no secrets (no-leak test).

### Phase 2: frontend-subagent (after or beside phase 1)

Files (only these): `src/main/resources/static/js/components/SolutionPanel.js` (new),
`src/main/resources/static/js/components/AssessmentComponent.js` (button in the evaluation card, `solutionPanel`
state, register the component, reset the cache with `evaluation`),
`src/main/resources/static/index.html` (one `<script>` tag for `SolutionPanel.js` after `CodeEditor.js` and before
`AssessmentComponent.js`), `src/main/resources/static/css/style.css`.
Behaviour and states: section 5. Do not edit backend files. Done when `node --check` passes on both JS files, the
script order is right, the panel is keyboard-operable (open, Tab, Esc, focus return) and all states render.

### Phase 3: manager review and docs (manager-subagent)

Review both phases against sections 2 and 3 (no secrets in any JSON, owner check, old rows), then apply the
ARCHITECTURE and README text below.

## 8. Docs text

ARCHITECTURE.md (apply after phase 1 lands):
- Section 4.4, new step after the polling step: "8. After a coding part is graded (`DONE` or `FAILED`) the page can
  open the solution panel: `GET /api/assessment/results/{id}/solutions` returns, per coding answer, the problem, the
  candidate's code, the model-written reference solution and the test counts. The data is a snapshot stored on
  `answer_evaluations` when the result is saved (`problem_json`, `reference_solution`, `solution_verified`); the
  harness and hidden tests are never stored or sent. 404 for other users' results, 409 while grading is pending."
- Section 5 table row: `GET /api/assessment/results/{id}/solutions` | Problem, own code, reference solution and test counts of each coding part (`SolutionsView`). 404 if missing or not the user's, 409 while a part is still `PENDING`. | Signed in, owner only.
- Section 6, `AnswerEvaluation` row: add `problemJson`, `referenceSolution` (TEXT), `solutionVerified` (nullable;
  null in rows from before 2026-12-20).
- Section 7: `SolutionPanel.js` in the component list and the load order (after `CodeEditor`, before
  `AssessmentComponent`).
- Section 8, security boundary: "The reference solution is sent only by `/solutions`, after grading and to the
  owner."
- Section 10: "No way into the panel from past results yet (there is no results history page)."

README line: "After a coding answer is graded, a 'View solution' button on the result page shows the problem, your
code and a model-written reference solution (one of many valid approaches)."

## 9. Risks

- Reference solutions of bank questions can be read by anyone who submits (assumption 5).
- The reference solution can be wrong or inefficient when the question has no tests (labelled) or even with tests
  (labelled "one of many valid approaches"); the panel must not say "correct answer".
- Sending the snapshot costs a few KB per request; no LLM call, no extra load.
- Schema change is additive (3 nullable columns); first start after deploying adds them; no constraint rebuild.
- The record call now needs the coding questions: any other caller of `LearningService.record` (tests) must be
  updated; compile will show them.
