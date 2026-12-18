# Progress on the feature plan (features A-G)

Saved 2026-12-15, at the user's request, to pick the work up again later.
The plan is `docs/feature-plan.md` (a copy of manager-subagent's plan; the original was in a temporary folder).

## Where we are

| Phase | Feature | State |
|---|---|---|
| 1 | E. Code runner safety | Done and approved |
| 2 | C + G. Code editor and keyboard accessibility | Done and approved |
| 3 | B. Verify code-snippet answers by running them | Done and approved |
| 4 | A. Background generation with progress | Done and approved (backend and frontend) |
| 5 | F. Coding progress on the dashboard | Not started |
| 6 | D1. Question bank | Not started |
| 7 | D2. Bank-built and pre-generated assessments | Not started |

## 2026-12-18: LM Studio replaced by Claude (through the Claude Code CLI)

`LlmClient` starts the local `claude -p` (user's sign-in, no API key, model `claude-sonnet-5-5`) through
`CommandRunner` / `ProcessCommandRunner`; settings `llm.command`, `llm.model`, `llm.read-timeout`; `JsonSchemas` got
`sanitizeForClaude`; tests and README updated. It first used the Messages API and became the CLI the same day (see the
Decisions log in `docs/ARCHITECTURE.md`). Open: check by hand `--system-prompt-file` and the restricted flags on the
installed CLI, whether thinking stays off, durations and quota use; stale "local model" comments; UI wording for
`modelBusy` and "usually about". Not yet run by hand against the real CLI.

## Phase 4: open items

1. Check by hand whether Anthropic stops the request after Cancel (the CLI process is killed).
2. The page was kept simple at the user's request: a status line, the elapsed time, Cancel, and a "Cancel it and start
   {level}" button on 409. There is no stage checklist and no leave confirmation.
3. Phases 1-4 are uncommitted changes on `master`. Phases 5-7 remain (plan: `docs/feature-plan.md`).

## Phase 4 API contract (as built)

All endpoints need sign-in. Errors are `{"message": "..."}`.

- `POST /api/assessment/generation?level=junior|mid|senior`
  - 202 + `GenerationStatus`: new job queued (the session remembers the job id).
  - 200 + `GenerationStatus`: the session's job of the same level is QUEUED, RUNNING or DONE (resume after a refresh).
  - 400 unknown level.
  - 409 `{"message": "An assessment for the Senior level is already being prepared. Cancel it first.", "level": "senior"}`
    when the session's QUEUED or RUNNING job is of another level.
  - 502 `claude` command missing or not starting (`claude --version`, checked before queueing, no model call; was an LM Studio check before 2026-12-18).
  - 503 queue full (1 running + 4 waiting).
- `GET /api/assessment/generation`: 200 `GenerationStatus`; 404 `"No assessment is being prepared."`.
- `DELETE /api/assessment/generation`: 204 (queued job removed, running job cancelled, session forgets it); 404 as above.
- `POST /api/assessment/start`: 200 `AssessmentView` (same shape as the old create response), clock starts now;
  404 no job; 409 `"The assessment is not ready yet."` / the failure message / `"Preparing the assessment was cancelled."`.

`GenerationStatus`: `jobId, level, levelLabel, status (QUEUED|RUNNING|DONE|FAILED|CANCELLED), source (GENERATED),
stages [{key, label, state: pending|current|done|skipped}], stageLabel, elapsedSeconds, typicalSeconds, queuePosition,
modelBusy, message`.
