# Progress

Updated 2026-12-22. The older feature plan (`docs/feature-plan.md`, phases 1-4 done) is history; the question bank and the new sections replaced its phases 5-7. Decisions are in `docs/ARCHITECTURE.md` section 11.

## What exists

- Assessment: 10 multiple-choice questions, one code review and one design question (free text, graded by the model item by item), timed per section, 100 points.
- Generation: background job with progress, up to 4 parallel `claude` calls, blind review and rewrite, snippet run check.
- Question bank: tables, generator with a Settings -> Generation page, usage-based stop (0.90 soft, 0.95 hard), assessments built from it (hybrid by whole group).
- 14 topics; the last three (Security, Messaging & Distributed Systems, Build & DevOps) are multiple choice only.
- Result page with a result panel for the graded code review and design (`docs/result-panel-plan.md`).
- Results history (Phase 2, step 2a, 2026-12-22): `GET /api/learning/results` and `/results/{id}`, new nullable column `question_attempts.options_json`, pages `/results` and `/results/:id`, dashboard card and navbar link. The page URLs `/results/**`, `/progress`, `/practice`, `/review` are already registered in `SpaController` and `SecurityConfig`; all four have router routes now. Code and tests are in; hand checks in a browser are pending (see below). Plan: `docs/phase2-plan.md`.
- Progress page (Phase 2, step 2b, 2026-12-22): `GET /api/learning/trends`, page `/progress` (points over time, topic accuracy with a trend, time per section; hand-written SVG with tables as text alternatives), dashboard card and navbar link. The results list now returns only the newest 100. Code and tests are in; hand checks in a browser are pending (see below).
- Practice mode (Phase 2, step 2c, 2026-12-22): `POST /api/practice/start` and `/api/practice/answer` (package `practice`), page `/practice` with the shared `QuizRunner` component, dashboard card and navbar link. Questions come from the bank only (no model call); the key of a question is sent only after it is answered, once. Answered questions are stored as servings of type `MCP`, apart from the assessments' `MC`. A start gets 409 while an assessment runs and 429 above `practice.max-starts-per-hour` (30). `GET /api/learning` now sends `no-store`. Code and tests are in; hand checks in a browser are pending (see below). A repeated answer is idempotent (200 with the first result, no 409 "Already answered."); the start checks its input before the rate limit counts it (a start that finds an empty bank still counts).
- Review mistakes (Phase 2, step 2d, 2026-12-22, closes Phase 2): table `review_items` (unique per user and question text, `@Version` column), `ReviewScheduler` writes items after a submit commits (never loses the result), Leitner boxes with gaps of 1, 3, 7, 14, 30 days, `GET /api/review/summary`, `POST /api/review/start` (409 `NOTHING_DUE`), `POST /api/review/answer`, page `/review` on the shared `QuizRunner`, a "Review (N)" link in the top bar, a "Review mistakes" dashboard card, `review.max-starts-per-hour` (30). Only assessments finished after this step make questions due (no backfill); unusable snapshots are postponed 365 days. Code and tests are in; hand checks in a browser are pending (see below).
- Security fixes (2026-12-22): registration validation, login clears the old session and changes its id, CORS limited to `http://localhost:8090`, random delimiters in grading prompts, global error handler.
- Subagents: manager, backend, frontend, content, qa, security, docs (README, "Working with agents").

## Not verified

- A real run against the Claude CLI: flags such as `--system-prompt-file`, durations, quota use, whether thinking stays off, whether a cancel stops Anthropic's count.
- The shape of `rate_limit_event` (usage gauge): read from the CLI's documentation, not from a live run.
- PostgreSQL: the app runs on the H2 file database (`spring.profiles.active: h2`); the current version has not been run on PostgreSQL.
- Browser checks: result panel, Generation page and the new topics were not opened in a browser by the agents; there is no JS test runner.
- Results history in a browser: keyboard order through the table, the screen-reader text of the status cells, polling of a `PENDING` part on the detail page, focus return from the result panel, and an old result (no options). Old results have no saved options and are not backfilled.
- Progress page in a browser: the SVG chart with a screen reader (summary label, legend), keyboard order and the `<details>` tables, the markers and line styles (shape, dash) being told apart, the sparklines, a result with fewer than 2 assessments, an old result, and the new `<header>` / `<nav aria-label="Main">` navbar on every page. Not checked either: the review and design lines use a hardcoded 30-point scale in the frontend.
- Practice mode in a browser: the setup form (level, topics, "All topics", disabled topics with no questions), the keyboard shortcuts (A-D, 1-4, Enter) and focus moves in `QuizRunner`, the screen-reader announcement of the result, the summary, the empty-bank screen, a replaced session ("Start again"), the 409 while an assessment is running, a short session (fewer questions than asked). The 429 limit was not tried against a running app. `PRACTICE_TOPICS` in the frontend must be kept equal to `AssessmentSchema.TOPICS`.
- Review mistakes in a browser (and with a real database over time): the review page and its summary, the "Review (N)" number in the top bar and its screen-reader label, the dashboard card, a full session with right and wrong answers, a repeat after a lost reply, two tabs, the schedule after days (nothing was run over real days; the tests use a fixed clock), PostgreSQL behaviour of the `version` column default for rows that existed before it.

## Open security points

Any signed-in user can start the bank generator (no admin role); no login brute-force protection; session cookie not `Secure`; code-runner sandbox not reviewed; username enumeration on register; registration is open to anyone, so a visitor can also read the whole bank through practice (only starts are limited, not answers).

## Next phases (long-term plan)

1. Phase 1 (done in this round): fixes, security review, result panel, new topics, docs.
2. Phase 2, learning loop (`docs/phase2-plan.md`): all four steps done in code and tests, hand checks in a browser pending: 2a results history, 2b progress page, 2c practice mode, 2d spaced repetition ("Review mistakes").
3. Next: Phase 3, better interviews: follow-up questions, question rating and flagging, bank balance by topic and used/unused counts. Start after the hand checks below, or at least after the review and practice checks, since Phase 3 builds on the same pages.
4. Then Phase 4, operations: export, backup, settings, CI.

## Hand checks the user must do in a browser (Phase 2)

Nothing here was opened in a browser by the agents (no JS test runner). Use two accounts where it says so.

1. Results page and history (`/results`, `/results/<id>`): the table by keyboard, the status text, a `PENDING` part that finishes while open, the result panel and focus return, an old result with no options.
2. Progress page (`/progress`): chart with a screen reader, the `<details>` tables, markers and line styles, a user with fewer than 2 assessments, the new `<header>` / `<nav>` bar on every page.
3. Practice (`/practice`): the setup form, shortcuts A-D, 1-4 and Enter, focus moves, the screen-reader result text, the summary, the empty bank, a replaced session ("Start again"), 409 while an assessment runs, a short session, 429 after 30 starts, a repeated answer (for example a double click on an option).
4. Review (`/review`): finish an assessment with a few wrong and unanswered questions, then open `/review` and the dashboard: the due number in the top bar and on the card, the box counts, start a session, answer right and wrong (box and next date shown), "Nothing is due" with the next date, 409 while an assessment runs, starting practice in the other tab and then answering the review ("Start again"), 429 after 30 starts. A question is due one day after a miss, so to see it come back sooner you would have to change `due_at` in the database yourself.
5. Result panel (`<result-panel>` on the result page and from `/results/<id>`): open, close with Escape, focus return, long code, a failed part.
6. Keep `PRACTICE_TOPICS` in `PracticeComponent.js` equal to `AssessmentSchema.TOPICS` when topics change.
