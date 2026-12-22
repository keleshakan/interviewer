# Result panel for the code review and the design question (plan, 2026-12-22)

Request: "Let's build a result panel for the code review and the design." It takes the place of the removed solution
panel (a modal opened from each evaluation card, `docs/solution-panel-plan.md`) for the new question types.

## 0. Assumptions (confirm with the product owner)

1. "Result panel" = a modal opened per question (code review, design) from its evaluation card, once that part is
   graded (`DONE`) or could not be graded (`FAILED`). It shows the question, the candidate's own answer, and what the
   grading found item by item. For the code review: every planted issue with its verdict (found / partly / missed),
   the model's one-sentence note, the expected fix, the category, and the line in the code it points at (highlighted).
   For the design: every rubric point with weight, verdict, note and the weighted share earned, plus the overall
   feedback. Both show score and points.
2. It adds a richer view only. The existing inline view stays as it is: "See what was expected" currently jumps to the
   review/design section, which shows the readonly answer and the `GradingItems` list under it. The button changes to
   open the panel (labels in section 5); the inline lists are not removed in this feature (cleanup later if the
   product owner finds them duplicate).
3. Still only reachable from the result page right after submitting. There is no results history page and no result
   id in any URL, so a refresh loses the page. The endpoint and the panel take only a result id, so a future history
   page can use both unchanged.
4. No new model call. Everything shown was produced by the grading that already ran.
5. Not in scope: showing a model "ideal answer" (does not exist; the planted `fix` and the rubric points are the
   reference), per-line comments from the candidate's text, editing or re-grading.

## 1. What exists today (verified in the code, not assumed)

The data is mostly already there. Section 1 of the request ("persist a snapshot") is already done by commit 968b2af:

| Need | Where it is after submit | State |
|---|---|---|
| Question text, code, context | `answer_evaluations.problem_json` (TEXT), written by `LearningService.record` through `AnswerEvaluation.attachQuestion` as the JSON of `GeneratedAssessment.CodeReviewQuestion` / `DesignQuestion` | exists |
| Planted issues (`category, location, description, fix`) and rubric (`point, weight`) | same JSON (`issues`, `rubric`) | exists, plain text |
| Verdict, note per item | `answer_evaluations.details_json`, a JSON list of `GradedItem(label, text, expected, weight, verdict, note)`; `label` is "CATEGORY · location" for an issue, null for a rubric point; list order equals issue/rubric order | exists (null while PENDING, FAILED and in older rows) |
| Overall feedback, score | `feedback`, `score`; points from `AssessmentPoints.answer` | exists |
| Candidate's answer | `answer_evaluations.answer` | exists (but `EvaluationView` does not return it; the page has it only in browser memory) |
| Session copy | removed at submit (`finish`); `GradingService.gradeInBackground` holds the questions in memory only while grading | not usable, not needed |

Missing for a useful panel: (a) the candidate's answer from the database, (b) where in the code each issue is (the
issue has only `location`, a method or field name; no line), (c) the weighted share earned per item (the 0.6 for
partial lives only in `GradingScores.PARTIAL_SHARE`; the page must not copy it), (d) a "this older result has no
details" state.

So: no new columns, no schema change, no migration. Rows from before 2026-12-21 have no `problem_json` for review or
design (and coding rows are not review/design): the panel says "not available for this older result".

## 2. Security

- Hidden until graded: the planted issues and the rubric stay out of `AssessmentView` (`CodeReviewView` carries only
  title, context, code; `DesignView` title, scenario, requirements). `AssessmentControllerTest` already asserts
  `PLANTED_ISSUE_MARKER`, `FIX_MARKER`, `RUBRIC_MARKER`, `issues` and `rubric` are absent from that JSON (line ~387).
  Keep that test; this feature must not change `AssessmentView`.
- Revealed only after the part is no longer `PENDING`, and only to the owner: same rule as the existing
  `GET .../evaluation`, so the new endpoint reveals nothing new (it adds only the candidate's own answer and a
  computed line number). 404 for unknown id, another user's result and unknown part key (never 403, so ids cannot be
  probed); 409 while that part is `PENDING`; `FAILED` is allowed (a grader failure must not hide the question), with
  the items shown without verdicts.
- The endpoint reads only the database, never the session, so an assessment in progress cannot leak through it and
  a new assessment does not change an old result. Bank-served groups are multiple choice only now: review and design
  are always written live for exactly one assessment, so the stored key belongs to that assessment alone.
- Storage in plain form: yes. `problem_json` holds the answer key (issues, fix, rubric) as readable text, like the
  candidate's answers; it is readable by whoever reads the database (operators), through the API only by the owner
  after grading. Not encrypted: the data is not secret after grading, and the database credentials are the real
  boundary (known issue: they are committed).
- Response header `Cache-Control: no-store` (own answer plus key), as `evaluation`.
- Future risk, to remember when step 2 of `2026-12-21` lands (review and design stored in the bank so `pickFull`
  works again): a bank question served again would let a candidate read its key from an old result. Then
  `pickFull` must exclude questions the user already has a result for, or `max-seen` must be 0 for review/design.
  Record this in the step 2 plan; nothing to do now.
- XSS: all text (code, answer, notes, issue text, model feedback) is model- or user-written. The panel renders it with
  `{{ }}` interpolation only, never `v-html`.

## 3. API

Decision: a new, separate, per-part endpoint, not an extension of `evaluation`.
`GET /api/assessment/results/{id}/review/{key}`, `key` = `review` or `design`. Signed in, owner only. No change to
`SecurityConfig` (everything under `/api/**` needs a session) and none to `SpaController` (no new page route).

Why separate: `evaluation` is polled every 5 s until both parts are done and already carries question and items of a
finished part on every poll; adding the answer (up to 12,000 characters each) and code would grow every poll for
data the candidate asks for once. Why per part: a part that is `PENDING` while the other is done gives a clean 409
for just that part, and the panel opens as soon as one card is done (review is graded first). Rejected: one endpoint
for both parts that returns 409 if either is pending (would lock the review panel until the design is graded); a
`/details` endpoint that merges both (same flaw); frontend-only from `evaluation` plus the answer in memory (works
today, but the line numbers and earned shares would be computed in JS, the 0.6 copied, and the panel could not be
reused by a future history page).

200 for `review`:
```json
{
  "key": "review",
  "status": "DONE",
  "available": true,
  "title": "string",
  "context": "string (what the code is for)",
  "scenario": null,
  "code": "string, the exact code that was shown",
  "requirements": [],
  "answer": "the candidate's review, empty string if none",
  "feedback": "string or null",
  "score": 80,
  "points": 24,
  "maxPoints": 30,
  "items": [
    {
      "label": "SECURITY · findByName",
      "category": "SECURITY",
      "location": "findByName",
      "line": 14,
      "text": "the planted issue",
      "fix": "the expected fix",
      "weight": 1,
      "earned": 1.0,
      "verdict": "COVERED",
      "note": "string or null"
    }
  ]
}
```
200 for `design`: same record; `context`, `code`, `category`, `location`, `line`, `fix` are null; `scenario` and
`requirements` (list of strings) are set; each item is `{label: null, text: "<rubric point>", weight: 1-3,
earned, verdict, note}`.

Field rules:
- `status`: `DONE` or `FAILED` (never `PENDING`: that is a 409).
- `available`: false when `problem_json` is null or unreadable (older result). Then `title`, `context`, `scenario`,
  `code` are null, `requirements` and `items` are empty, and `answer` is still returned.
- `verdict`: `COVERED` / `PARTIAL` / `MISSED`, null for every item when `FAILED` (no `details_json`). `note`, `score`,
  `points`, `feedback` are null when `FAILED`. `maxPoints` is always set (`AssessmentPoints.answerMax`).
- `earned`: weight times the share of the verdict (1.0 covered, `GradingScores.PARTIAL_SHARE` partial, 0 missed),
  rounded to one decimal; null when the verdict is null. Together the items add up to `score` as a percentage of the
  total weight (`score` stays the server's number from `GradingScores.open`; the panel shows both).
- Items are built from the question (issues in order, or the rubric in order) and the verdict/note from
  `details_json` at the same index; if `details_json` is missing or its length differs, verdict and note are null
  (no guessing).
- `line`: 1-based number of the first line of `code` that contains `location` as a whole identifier (strip a
  trailing `()` or parameters, and use the last segment of `Class.method`); null when it is not found. Computed on
  the server by a small pure helper, so tests can pin it.
- Cached-by-browser: no, `Cache-Control: no-store`.

Errors, all `{"message": "..."}`: 401 not signed in (existing entry point); 404 unknown result, not the user's, or
`key` not `review`/`design`, or the result has no evaluation of that type (an older coding-only result); 409 when the
part is `PENDING`: "This answer is still being graded. The details open when grading is finished.".

## 4. Backend tasks (phase 1, backend-subagent)

Files (only these):
- `src/main/java/interviewer/inw/grading/ReviewView.java` (new record: the shape above; nested `Item`). Package
  `grading`, next to `EvaluationView`.
- `src/main/java/interviewer/inw/grading/ReviewViews.java` (new, package-private final class with static pure
  methods): builds a `ReviewView` from an `AnswerEvaluation` and the result (reads `problem_json` into
  `GeneratedAssessment.CodeReviewQuestion` or `DesignQuestion` with the same `JsonMapper` style as `GradingService`,
  reads `details_json` as `List<GradedItem>`, computes `line` and `earned`). Any `JacksonException` gives
  `available = false` and a WARN log, like `GradingService.readMap`.
- `src/main/java/interviewer/inw/grading/GradingScores.java`: add a package-private
  `static double share(GradedItem.Verdict)` (1.0 / `PARTIAL_SHARE` / 0.0) and use it inside `open`, so the formula
  and the panel share one definition.
- `src/main/java/interviewer/inw/grading/ReviewNotReadyException.java` (new, small public runtime exception with the
  message above).
- `src/main/java/interviewer/inw/grading/GradingService.java`: add
  `@Transactional(readOnly = true) Optional<ReviewView> review(Long resultId, String username, String key)`. Empty
  for unknown id, other user, unknown key, or no evaluation of that type; throws `ReviewNotReadyException` for
  `PENDING`. Same owner check as `evaluation`. Keep the logic thin; it lives in `ReviewViews`.
- `src/main/java/interviewer/inw/grading/GradingController.java`: `GET /{id}/review/{key}` returning 200 with
  `CacheControl.noStore()`, 404 on empty; a local `@ExceptionHandler(ReviewNotReadyException.class)` returning 409
  `{"message": ...}` (a controller-level handler wins over `ApiExceptionHandler`, as its Javadoc says).
- Do not touch `AssessmentController`, `AssessmentView`, `LearningService`, `AnswerEvaluation`, `EvaluationView`,
  `SecurityConfig`, `SpaController`, the generator or the bank.

Tests (JUnit, Mockito, same style as `GradingServiceTest`, which already builds a result with
`attachQuestion`; new `src/test/java/interviewer/inw/grading/ReviewViewsTest.java` and cases in
`GradingServiceTest.java`, plus a controller case in a new `GradingControllerTest.java` calling the controller method
directly as the existing controller tests do):
- Owner gets the review part: title, context, code, answer, items in issue order with category, location, fix,
  weight 1, verdict, note, `earned` (covered 1.0, partial 0.6, missed 0.0), `score`, `points`, `maxPoints`.
- Design part: scenario, requirements, rubric items with weights 1-3 and `earned` = weight x share, `label`/`code`
  null.
- Other user's result, unknown id, unknown key, and a result with only a `CODING` evaluation: empty (404).
- `PENDING` part: `ReviewNotReadyException` (409); the other part of the same result still opens.
- `FAILED` part: allowed, items present with null verdict/note/`earned`, `score` null, answer present.
- Older row (`problem_json` null) and an unreadable `problem_json`: `available = false`, answer kept, no exception.
- `details_json` null or wrong length with a good question: items with null verdicts (no index shifting).
- `line`: method declaration found; field; `findByName()` and `OrderService.findByName` forms; a name inside a longer
  identifier does not match (`find` must not match `findByName`); not found gives null; first occurrence wins.
- No leak: serialise the `ReviewView` of a pending-to-done question and check it contains no field outside the
  contract (no `problemJson`, `detailsJson`); and keep the existing `AssessmentControllerTest` no-leak assertion
  untouched and passing.
- Controller: 200 has `Cache-Control: no-store`; 404; 409 body `{"message": ...}` (via the controller handler).

Done when: `gradlew test --tests` for the classes above and the existing `GradingServiceTest`,
`LearningServiceRecordTest`, `AssessmentControllerTest` pass (compile and test only; the dev server is the user's),
and no schema file or entity changed.

## 5. Frontend tasks (phase 2, frontend-subagent; after phase 1 or against the contract with a stub)

Files (only these): `src/main/resources/static/js/components/ResultPanel.js` (new),
`src/main/resources/static/js/components/AssessmentComponent.js`, `src/main/resources/static/index.html` (one
`<script>` tag for `ResultPanel.js` before `AssessmentComponent.js`, for example right after `SeniorityComponent.js`),
`src/main/resources/static/css/style.css`. No backend files.

Where the buttons live: in each `evaluation-card` on the result section of `AssessmentComponent.js`, replacing the
existing "See what was expected" button (same condition today: `part.state === 'done'`; change to
`done || failed`). Labels: "See the review details" (key `review`) and "See the design details" (key `design`).
Opening sets `resultPanelKey = part.key`; the panel is rendered at the end of the template next to the
`.focus-warning-backdrop` block as `<result-panel v-if="resultPanelKey" :result-id="result.resultId"
:initial-key="resultPanelKey" :parts-state="{review: <state>, design: <state>}" @close="closeResultPanel">`. Register
it in `components`. Reset `resultPanelKey` with `evaluation` (in `startPolling` and where line ~651 resets). The page
keeps the opener's element (`event.currentTarget`) so focus can return to it on close.

`ResultPanel.js` (global `const ResultPanel`; its constants must not clash with other globals; use its own
`PANEL_VERDICTS = { COVERED: 'Found', PARTIAL: 'Partly', MISSED: 'Missed' }`, do not rely on `VERDICT_TEXT` from the
later script):
- Dialog: `role="dialog"`, `aria-modal="true"`, `aria-labelledby` the heading (`Review: <title>` or
  `Design: <title>`; "Result details" while loading). Reuse `.focus-warning-backdrop` positioning idea with new
  classes `.result-backdrop` and `.result-dialog` (max-width about 1000px, max-height 90vh, inner scroll).
- Focus: on open move focus to the close button; Tab and Shift+Tab wrap between the first and last focusable inside;
  Esc closes; a click on the backdrop closes; on close focus returns to the opener. Body scroll is not locked.
- Switching: a `role="group"` pair of buttons "Code review" and "Design" with `aria-pressed`; a button is disabled
  (with a visible "grading..." text, not only grey) when the parent says that part is still pending. The panel
  fetches the part on first need and keeps each loaded part in its own data while open (reopening refetches; it is
  one small database read).
- Data: `fetch('/api/assessment/results/' + resultId + '/review/' + key, {credentials: 'include'})`. 401: clear
  `localStorage` (`authenticated`, `username`) and `this.$router.push('/login')`, as `handleUnauthorized` does.
  Guard against stale responses when the user switches fast (token per request, as `pollEvaluation` uses `pollId`).
- States: loading (`spinner spinner-sm` with "Loading the details..." in an `aria-live="polite"` region); error
  (the server's `message`, else "Could not load the details.", with a "Try again" button); 409 shows the server
  message and no retry loop; `available === false` shows "Details were not saved for this older result." plus the
  candidate's answer if present; `status === 'FAILED'` shows "This answer could not be graded automatically." above
  the question, the answer and the items without verdicts (chip text "Not graded"); empty `items` shows nothing for
  that list.
- Layout, top to bottom, one scroll: summary line (points `points / maxPoints`, score, "3 of 5 issues found, 1
  partly" computed from verdicts) and the model's `feedback`; then for the review: the code (numbered `<pre>`, below),
  the issue list, "Your review"; for the design: scenario, requirements, the rubric list, "Your design". The
  candidate's answer is a `<pre class="prewrap">` with `max-height` and scroll, labelled by a visible heading.
- Code view: no read-only code component exists any more (`CodeEditor` was removed; the only code display is the
  numbered `<pre class="code-snippet code-numbered">` inline in `AssessmentComponent.js` line ~248). Reuse that markup
  and the existing `.code-numbered`, `.code-line`, `.line-no` classes in the panel (keep it a simple `<pre>`). A line
  that is some item's `line` gets class `code-line-flagged` plus the verdict class, and a visible tag "Issue N" at the
  end of the line (and an `sr-only` "Issue N:" before it), so it is not colour alone. Several issues on one line: list
  all numbers. In the issue list each item is numbered "Issue N" and shows "line 14" when `line` is set (plain text,
  no scroll-linking).
- Item rendering: reuse the `grading-item` look (`.grading-item.verdict-*`, `.verdict-chip`, `.grading-label`,
  `.grading-weight`, `.grading-note`): chip text from `PANEL_VERDICTS` (the word is shown, so colour is never the
  only signal), label or "Point N", `weight` when above 1, `text`, "Fix:" with `fix`, the note, and for the design
  "Earned x of weight". Items never use `v-html`.
- Keyboard shortcuts of the page: `onShortcut` already returns unless `section === 'mc'` and the panel opens only
  from the result section; still add `this.resultPanelKey` to the early-return line in `onShortcut` (line ~1223) so
  A-D, 1-4 and Enter are ignored while the panel is open even if that changes.
- CSS in `css/style.css` only, with existing variables: `.result-backdrop`, `.result-dialog`,
  `.result-dialog-head`, `.result-answer`, `.code-line-flagged` (background tint plus left border per verdict, and a
  non-colour tag), `.issue-tag`. The `.code-numbered` max-height (32rem) stays.

Done when: `node --check` passes on `ResultPanel.js` and `AssessmentComponent.js`; the script order in
`index.html` is right; keyboard operation (open, Tab wrap, Esc, focus returns) and all states render by reading the
code (the user runs the app; do not start a server).

## 6. Order and phases

1. Phase 1: backend-subagent (section 4). It fixes the JSON.
2. Phase 2: frontend-subagent (section 5). It can start at once from the contract in section 3 using a hand-written
   stub response, but is only testable after phase 1. It edits `AssessmentComponent.js`, `ResultPanel.js`,
   `index.html` and `style.css`; phase 1 edits none of these, so the two can run in parallel without touching the
   same file.
3. Phase 3: manager review of both against sections 2 and 3, then the docs below.

## 7. Docs text (apply after phase 1 lands)

`docs/ARCHITECTURE.md`:
- Section 3, `grading` row: add `ReviewView` / `ReviewViews` (the panel's data), `ReviewNotReadyException`.
- Section 4.4, new step 8: "After a part is graded (`DONE` or `FAILED`) the page can open the result panel:
  `GET /api/assessment/results/{id}/review/{key}` (`key` `review` or `design`) returns the question, the candidate's
  answer, and every planted issue or rubric point with its verdict, note, weight, earned share and (code review) the
  line in the code. It reads only the snapshot already stored on `answer_evaluations` (`problem_json`,
  `details_json`, `answer`); no new columns. 404 for other users' results, unknown keys and older coding-only
  results, 409 while the part is `PENDING`."
- Section 5 table row: `GET /api/assessment/results/{id}/review/{key}` | `ReviewView` of one part: question, own answer, items with verdicts. `Cache-Control: no-store`. 404 if missing, not the user's or unknown key; 409 while `PENDING`. | Signed in, owner only.
- Section 7: `ResultPanel.js` in the component list and the load order (before `AssessmentComponent`).
- Section 8, security boundary: the answer key is sent only by `.../evaluation` and `.../review/{key}`, after that
  part is graded and to the owner.
- Section 10: "No way into the result panel from past results yet (there is no results history page)."
- Decisions entry (2026-12-22): "A result panel shows the graded code review and design. Decision: new per-part
  endpoint `GET .../review/{key}` over the existing snapshot (`problem_json`, `details_json`, `answer`), with the
  line of each planted issue and the earned share computed on the server; a modal opened from each evaluation card.
  Reason: the data was already stored; the polled `evaluation` endpoint should stay small; per-part keeps a pending
  part from locking a finished one; the 0.6 partial share stays in one place. Alternatives rejected: extending
  `evaluation` (every 5 s poll would carry code and answers); one endpoint for both parts (409 would lock the
  finished one); frontend-only from `evaluation` (duplicates the score formula, not reusable by a history page);
  new columns or table (nothing missing). Limits: older results show 'not available'; the line is the first mention
  of the issue's `location`, a heuristic; no entry from past results. Risk: when review and design questions enter
  the bank, served-again questions would reveal their key from an old result."

`README.md` (one line, in the section that describes grading): "After the code review and the design answer are
graded, a details button on the result page opens a panel with the question, your answer, and every planted issue or
rubric point with its verdict, a note and, for the code review, the line it refers to."

## 8. Risks and checks by hand

- No migration, no new column: nothing to roll back. An older database simply returns `available: false` for old
  rows.
- Model-written text is shown as plain text only; check by hand that code containing `<` and `{{` renders literally.
- The `line` heuristic can point at a call site instead of the declaration when the method name appears earlier in
  a field comment; acceptable, it is shown as "line N" only.
- Items whose `details_json` length does not match are shown without verdicts instead of misaligned: check that a
  result graded by an older build still renders.
- Check by hand: the review panel opens while the design is still `PENDING`; Esc returns focus to the button;
  narrow window; a 12,000 character answer scrolls inside its box.
- Two copies of the key data (the inline lists under the textareas and the panel) until the product owner chooses
  one; no inconsistency risk since both come from the same stored rows.
