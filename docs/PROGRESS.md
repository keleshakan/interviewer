# Progress on the feature plan (features A-G)

Saved 2026-12-15, at the user's request, to pick the work up again later.
The plan is `docs/feature-plan.md` (a copy of manager-subagent's plan; the original was in a temporary folder).

## Where we are

| Phase | Feature | State |
|---|---|---|
| 1 | E. Code runner safety | Done and approved |
| 2 | C + G. Code editor and keyboard accessibility | Done and approved |
| 3 | B. Verify code-snippet answers by running them | Done and approved |
| 4 | A. Background generation with progress | **Backend written, not reviewed; frontend not started** |
| 5 | F. Coding progress on the dashboard | Not started |
| 6 | D1. Question bank | Not started |
| 7 | D2. Bank-built and pre-generated assessments | Not started |

Nothing is committed yet (phases 1-4 are uncommitted changes on `master`).

## Phase 4: what is done (backend)

- New in `assessment/`: `GenerationStage`, `GenerationProgress`, `GenerationCancelledException`, `GenerationJob`,
  `GenerationJobs`, `GenerationStatus`, `GenerationController`.
- Changed: `AssessmentGenerator` (stage reports, cancel passes through the rewrite and reference-run catches),
  `QuestionReviewer` (cancel passes through), `AssessmentController` (old `POST /api/assessment?level=` removed; new
  `POST /api/assessment/start` and `begin(...)`), `GradingService.backlog()`, `LlmClient.checkAvailable()` and
  interrupt handling, `README.md` (one Features line).
- Tests: new `GenerationJobsTest`, `GenerationControllerTest`, `MutableClock` (shared test clock); updated
  `AssessmentControllerTest`, `AssessmentGeneratorFlowTest`, `LlmClientTest`.

## Phase 4: what is left

1. Run the tests once: `./gradlew.bat test --tests "interviewer.inw.*" -q`. The last run had 278 tests, 1 failure, 1
   skipped: a timing race in `GenerationJobsTest.stagesAreDoneCurrentPendingOrSkipped` (it checked `backlog()` a moment
   too early). The test was fixed afterwards but not run again, because the user asked to stop running the suite.
2. manager-subagent reviews the backend against the plan, then updates `docs/ARCHITECTURE.md` (the Phase 4 entries
   are listed in the plan).
3. frontend-subagent builds the Phase 4 frontend (`GenerationProgress.js`, `index.html`, `AssessmentComponent.js`,
   `style.css`). Until then **the page cannot start an assessment**, because it still calls the removed
   `POST /api/assessment?level=`.

## Phase 4 API contract (as built)

All endpoints need sign-in. Errors are `{"message": "..."}`.

- `POST /api/assessment/generation?level=junior|mid|senior`
  - 202 + `GenerationStatus`: new job queued (the session remembers the job id).
  - 200 + `GenerationStatus`: the session's job of the same level is QUEUED, RUNNING or DONE (resume after a refresh).
  - 400 unknown level.
  - 409 `{"message": "An assessment for the Senior level is already being prepared. Cancel it first.", "level": "senior"}`
    when the session's QUEUED or RUNNING job is of another level.
  - 502 LM Studio unreachable or model not loaded (checked with `GET {llm.base-url}/models` before queueing).
  - 503 queue full (1 running + 4 waiting).
- `GET /api/assessment/generation`: 200 `GenerationStatus`; 404 `"No assessment is being prepared."`.
- `DELETE /api/assessment/generation`: 204 (queued job removed, running job cancelled, session forgets it); 404 as above.
- `POST /api/assessment/start`: 200 `AssessmentView` (same shape as the old create response), clock starts now;
  404 no job; 409 `"The assessment is not ready yet."` / the failure message / `"Preparing the assessment was cancelled."`.

`GenerationStatus`: `jobId, level, levelLabel, status (QUEUED|RUNNING|DONE|FAILED|CANCELLED), source (GENERATED),
stages [{key, label, state: pending|current|done|skipped}], stageLabel, elapsedSeconds, typicalSeconds, queuePosition,
modelBusy, message`.
