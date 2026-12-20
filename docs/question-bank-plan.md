# Question bank generator (Settings -> Generation): plan (2026-12-19)

Author: manager-subagent. Builds on `docs/feature-plan.md` phases 6 (D1, bank storage) and 7 (D2, bank-built
assessments), adapted to the user's request of 2026-12-19: *a "Generation" section under Settings; Start makes the app
generate questions continuously and save each checked question in the database; it stops when Claude usage reaches
80% or when the user presses Stop.*

Rules for everybody: nobody starts the app or a server, nobody runs Gradle except backend-subagent with
`./gradlew.bat test --tests "interviewer.inw.*" processResources -q`, and **no task makes a real model call**. The
working tree is `master` at `105a2be`, clean. Phases 5, 6 and 7 of `docs/feature-plan.md` are NOT built yet.

File ownership as before: backend-subagent owns `src/main/java/**`, `src/test/**`, `src/main/resources/*.yaml` and
`README.md`; frontend-subagent owns `src/main/resources/static/**` (and `README.md` in a frontend-only phase).
Phases are built one after another by the same subagent, so no file is edited by two agents at once; the only
parallel work allowed is phase E (frontend) beside phase C2 (backend), because they share no file.

---

## 0. Facts checked before planning

- **Claude CLI**: version 2.1.353 (`claude --version`). `claude --help` lists `--output-format text|json|stream-json`,
  `--include-partial-messages`, `--max-budget-usd`. There is no `claude usage` subcommand, and `--help` mentions no
  usage or rate-limit flag.
- **`LlmClient`** today runs `--output-format json` and reads `result`, `structured_output`, `is_error`, `subtype`,
  `api_error_status`, `stop_reason`, `usage.input_tokens/output_tokens`, `duration_ms`. It reads **no** rate-limit data.
  A subscription limit becomes a plain `LlmException("Your Claude usage limit has been reached...")`, not retried
  (`isUsageLimit`: "usage limit", "limit reached", "resets"). A 429 is retried 3 times, then "Claude is rate limiting
  requests". No test fixture contains rate-limit fields (searched `src/`).
- `GenerationJobs.backlog()` is package-private, `GradingService.backlog()` is public. `LlmClient` has one fair
  semaphore of `llm.max-concurrent` (default 4) shared by everything.
- `QuestionReviewer.review` already accepts any number of questions (it uses `questions.size()`), but it swallows a
  failed review and returns "no flags", so a caller cannot tell "reviewed, fine" from "review failed".
- `AssessmentGenerator.improve()` mixes finding problems and rewriting. The bank needs the finding part alone.
- `GeneratedAssessment` has no pattern, kind or group (the plan's phases 5 and 6 add them). This plan avoids touching
  that record (many tests build it).
- `CodingPlan.pattern` is a long prompt description, not a label (phase 5 item 1 gives short stable names).
- The Settings page is one small component with an "Account" `info-section`. `/settings` is already in `SpaController`
  and in `SecurityConfig.permitAll`, and every `/api/**` path not listed is `authenticated()`. **This feature adds
  no page, so none of the three "new page" places change.**

## 1. Usage monitoring: what the CLI really exposes

Investigated without any model call and without reading `~/.claude` (no credentials were opened). The official-docs
helper (claude-code-guide) cannot be started from this role, so the evidence is the installed binary itself: its
embedded schema descriptions (`grep -a` over `claude.exe` for field names) and `--help`.

**What exists in CLI 2.1.353 (evidence from the binary's own documentation strings, NOT from a live run):**

1. The CLI reads the response headers `anthropic-ratelimit-unified-*` of every request for subscription (OAuth)
   sessions and keeps, per window, `utilization` (a **fraction of the window used, usually 0-1; can exceed 1**),
   `resetsAt` (unix epoch **seconds**), `status` (`allowed`, `allowed_warning` once past a warning threshold,
   `rejected` at the limit) and `surpassedThreshold` (highest warning threshold passed, fraction). Windows named in
   the binary: `five_hour` (the session), `seven_day` (weekly), `seven_day_opus`, `seven_day_sonnet` (per-model weekly,
   only for accounts that have them). Top-level `status`/`utilization`/`rateLimitType`/`resetsAt` describe the
   currently limiting window. Also `isUsingOverage` / `overageStatus` (paid extra usage). The text says these are
   **always absent for API-key, Bedrock and Vertex sessions**: they exist only with the user's subscription sign-in,
   which is what this app uses.
2. The CLI emits a message of type **`rate_limit_event`** carrying a `rate_limit_info` object (strings
   `rate_limit_event`, `rate_limit_info`, `rateLimitType`, `resetsAt`, `five_hour`, `seven_day*`, `utilization` are in
   the binary). "Events are emitted when a window's rounded percentage, reset time, status or threshold moves."
   Such events are part of the **`stream-json`** output. `stream-json` in `-p` mode needs `--verbose`.
3. The interactive status line receives `rate_limits` / `used_percentage` data and `/usage` shows the same numbers,
   but both exist only in interactive sessions; this app runs `-p` with `--disable-slash-commands`. Rejected.
4. The JSON result (`--output-format json`) carries `total_cost_usd` and `usage` (strings present in the binary) and
   `modelUsage`, which is the basis of the fallback below.

**NOT verified (needs one real call, which the plan forbids; the user decides when to run it):**
- That the single-object `--output-format json` result contains any rate-limit field. Assumed NOT.
- The exact JSON shape of a `rate_limit_event` line: top-level fields only, or per-window entries (the binary
  describes both a "currently limiting window" form and an "every window" form). The parser must accept both.
- That `stream-json` with `--json-schema` still puts the answer in a final `result` line's `structured_output`,
  exactly like `json`. Assumed yes (same result object), checked by the safe fallback in section 3.
- That `utilization` is a 0-1 fraction on this account (the doc says "usually").
- Whether Anthropic counts a killed (cancelled) request fully.

**One-time manual check for the user (costs a few tokens; run in an empty folder, not in the project):**
`echo Say OK | claude -p --output-format stream-json --verbose --model claude-sonnet-5-5 --no-session-persistence --tools ""`
and look for a line that contains `"type":"rate_limit_event"` and `five_hour`. If it is there, the monitor below is
live; if not, the estimate fallback is the only gauge. The app logs once at INFO which source it ended up using.

**Design (both paths are built; the CLI one is preferred and the other two are labelled):**

| `usage.source` | When | Gauge |
|---|---|---|
| `CLI` | a `rate_limit_event` with a utilization was seen and its window has not reset yet | real account utilization per window; the highest of the watched windows (default `five_hour` and `seven_day`) decides |
| `ESTIMATE` | no CLI observation, and `llm.usage.estimate-budget-usd-5h` > 0 | this app's own `total_cost_usd` summed over a rolling 5 hours, divided by the configured budget. **A guess**: the app cannot know the real plan budget, and it does not see usage of other Claude Code sessions on the same account. The user must calibrate the number. |
| `NONE` | neither | no gauge. Start needs an explicit "I understand, run without a usage gauge" confirmation (`acknowledgeNoGauge: true`); the job still stops at the first usage-limit error from the CLI. |

Fixed behaviours, all sources:
- Threshold `bank.generation.usage-threshold` = **0.80** (fraction). Checked **between batches**: a batch (about two
  model calls) finishes and is saved, then the job stops with reason `USAGE_THRESHOLD`. Overshoot is at most one batch.
- Hard stop `bank.generation.hard-stop` = **0.95**, or any window `status` = `rejected`, or a usage-limit error: the
  running call is interrupted at once (reason `USAGE_LIMIT`).
- Observations expire when their `resetsAt` has passed (the window reset; utilization is unknown again until the
  next response).
- At Start, if the last known observation is still current and already >= threshold, Start is refused with 409 and
  the reset time. After a fresh app start nothing is known: the first batch runs, then the gauge exists.
- The gauge is **account-wide**: a candidate's assessment, grading and the user's own Claude Code use all move it, and
  all of it stops the bank job. That is the wanted behaviour.
- Nothing about credentials is read, logged or sent: only the numbers above.

## 2. Decisions (with assumptions)

1. **A separate bank job, separate from candidate generation.** New `BankGenerationService` with its own single daemon
   thread, so a candidate's `GenerationJobs` queue never waits behind it. One bank run at a time.
2. **The unit of work is a batch, not an assessment**: one model call that writes one group (3 story, 3 code or 4
   concept multiple-choice questions, or 2 coding questions) for one level, then the checks, then the blind review of
   that group, then save. Questions are saved after every batch, so stopping loses at most one batch.
3. **Only clean questions are saved**: no rewrite stage in bank mode (a flagged question is dropped and counted as
   `rejected`; rewriting would cost a call per few questions and rewritten questions are not reviewed again, so they
   would fail the phase-6 "checked" rule anyway). Multiple choice needs: rule checks, soft checks, snippet verdict not
   MISMATCH, **and a completed review with no flag**. Coding needs >= `MIN_TESTS` (3) hidden tests with at least 2
   distinct outputs (the reference ran). If `assessment.review.enabled` is false the bank job refuses to start (409):
   unreviewed questions are not "checked".
4. **Balance**: each batch picks the (level, cell) with the lowest `count / perAssessment`, where the cells and their
   per-assessment sizes are story 3, code 3, concept 4, coding 2, over the selected levels, skipping cells at their
   target; ties random. This rotates over JUNIOR/MID/SENIOR and all four kinds and keeps the bank usable for phase 7
   (3/3/4 + 2 per level). Topics, kinds, themes and coding patterns come from `QuestionPlan.random`, which already
   picks distinct random ones per call; there is **no topic filter** in the UI (assumption), but the stats show counts
   per topic and pattern so skew is visible.
5. **Targets**: `targetMcPerLevel` and `targetCodingPerLevel`, both optional; null = "until stopped". A level whose cells
   are all at target is skipped; when every selected level is done the run ends `COMPLETED` (reason `TARGET_REACHED`).
6. **De-duplication**: exact (SHA-256 of normalized text, unique column) plus a near-duplicate check (word-set Jaccard
   >= 0.75 against the most recent 300 questions of the same level and topic, or the same level and pattern for coding).
   A race on the unique index counts as a duplicate, never as a failure.
7. **Yield to candidates**: the bank job uses **one `claude` process at a time** (`llm.max-concurrent` stays the single
   budget; a candidate generation needs up to 4, so at the default of 4 it leaves 3 running at once, which is fine, and
   at 1 it still works). At every stage boundary the bank job waits while
   `GenerationJobs.backlog() > 0 || GradingService.backlog() > 0` (poll every 2 s, interruptible, state phase
   `WAITING_FOR_CANDIDATE`). A call already running is not interrupted (at most one call of delay for the candidate).
8. **Stop** = interrupt the bank thread: `ProcessCommandRunner` already kills the `claude` process and its children and
   `LlmClient` never retries an interrupt; the job then ends `STOPPED` (reason `USER`). The current unsaved batch is lost.
9. **Errors**: a failed batch (timeout, cut-off, malformed, 429 after the client's own 3 attempts) increments
   `consecutiveFailures`, waits `backoff-initial` (30 s) doubling to `backoff-max` (5 min), interruptible, then goes
   on; a success resets it. `max-consecutive-failures` (5) -> `FAILED`, reason `TOO_MANY_FAILURES`, with the last
   message. Not signed in, command missing -> `FAILED` at once. A usage-limit error -> `STOPPED`, reason `USAGE_LIMIT`.
   To tell these apart `LlmClient` throws three new `LlmException` subclasses (like `LlmCutOffException`).
10. **Restart safety**: the run lives in memory only. After a restart the state is `IDLE`; nothing resumes by itself
    (no scheduler, no startup hook). The bank's rows are in the database, so the counts survive.
11. **Auth**: any signed-in user can start and stop (there is no admin role). Start spends the account owner's Claude
    quota, so `bank.generation.enabled` (default `true`) can switch the endpoints off (403). Revisit when roles exist.
12. **The candidate generation path does not save to the bank yet.** Phase 6's saving from `GenerationJobs` needs
    `QuestionMeta` threaded through `GeneratedAssessment` and the whole test suite; it is a separate, later change.
    The bank service is written so that change only calls `QuestionBank.save...`.
13. **Phase 7 later** consumes the bank through `QuestionBank` queries (unretired, level, unserved); the tables here
    already carry what its `BankAssembler` needs: level, group, kind, topic, `asks_what_is_wrong`, pattern, `retired`,
    `times_used`, `last_used_at`. The `bank_servings` table of phase 6 is NOT created now (nothing writes it).

Assumptions to state to the user: one bank run at a time; batch-level saving; rewritten/flagged questions are dropped;
threshold applies to the highest of `five_hour` and `seven_day`; no auto-resume after a window resets (Start again);
no topic picker; any signed-in user may run it.

## 3. Data model (new tables, created by Hibernate; `ddl-auto: update`)

New package `interviewer.inw.bank`. Entities never leave the package as JSON (no controller returns one).
Avoid SQL reserved words as column names (`constraints`, `group`).

`bank_mc_questions` (`BankMultipleChoice`)

| column | type | notes |
|---|---|---|
| id | bigint identity | |
| seniority | varchar(20), `@Enumerated(STRING)`, not null | add to `EnumCheckConstraints.COLUMNS` |
| question_group | varchar(10) not null | `story`, `code`, `concept` |
| kind | varchar(40) not null | `QuestionKinds` name |
| asks_what_is_wrong | boolean not null | from the kind (phase 7 uses it) |
| topic | varchar(100) not null | one of `AssessmentSchema.TOPICS` |
| scenario, code | TEXT, nullable | `columnDefinition = "TEXT"` like `QuestionAttempt` |
| question, correct_answer, explanation | TEXT not null | |
| wrong_answers | TEXT not null | JSON array of 3 strings (the options only; mistakes are not stored) |
| verified_by_run | boolean not null | snippet verdict MATCH |
| content_hash | varchar(64) not null **unique** | SHA-256 hex of normalized scenario + code + question |
| retired | boolean not null default false | switch a bad question off by SQL |
| times_used | int not null default 0 | incremented by phase 7 when served |
| last_used_at | timestamp, nullable | |
| source | varchar(20) not null | `BANK_JOB` now; `CANDIDATE` later |
| model | varchar(60) | `llm.model` at creation |
| created_at | timestamp not null | from `Clock` |

Indexes: (seniority, question_group, retired), (seniority, topic).

`bank_coding_questions` (`BankCodingQuestion`): id; seniority (enum, same constraint entry); difficulty varchar(20);
pattern varchar(60) (the short name, see phase A); title varchar(200); description, problem_constraints, starter_code,
harness, reference_solution TEXT (harness and reference are **server-side only**); parameter_names, examples,
test_cases TEXT (JSON: `["nums","target"]`, `[{"input","output"}]`, `[{"input","expectedOutput"}]`); test_count int;
content_hash varchar(64) not null unique (normalized title + description); retired, times_used, last_used_at, source,
model, created_at as above. Index (seniority, pattern, retired).

JSON columns: `bank/JsonColumns.java` holds `AttributeConverter<List<String>, String>` and converters for the two
record lists, using Jackson 3 (`tools.jackson.databind.json.JsonMapper`, as `LlmClient`).

---

## Phase A. Bank storage, de-duplication, statistics (backend only)

Goal: the bank can be written to and counted; nothing generates yet. Depends on nothing.

**Create** (all under `src/main/java/interviewer/inw/bank/`):
1. `BankMultipleChoice`, `BankCodingQuestion` (entities above, with a constructor taking all fields, getters, no
   setters except `retired`), `BankMultipleChoiceRepository`, `BankCodingQuestionRepository` (JPA).
   Repository methods (JPQL, so H2 and PostgreSQL both work): `boolean existsByContentHash(String)`;
   `List<Object[]> countByLevelGroupAndTopic()` (`select seniority, questionGroup, topic, count(q) ... where retired =
   false group by ...`); the same for coding by seniority and pattern; `List<BankMultipleChoice>
   findTop300BySeniorityAndTopicAndRetiredFalseOrderByIdDesc(...)` (and the coding variant by pattern) for the
   near-duplicate check.
2. `JsonColumns` (converters).
3. `ContentHash` (pure, package-private): `normalize(String)` = lower case, every whitespace run to one space, trim;
   `multipleChoice(scenario, code, question)` and `coding(title, description)` -> SHA-256 hex.
4. `NearDuplicates` (pure): `static boolean similar(String a, String b)` = Jaccard of the sets of words (lower-cased
   words of 3+ letters/digits) >= `0.75`.
5. `QuestionBank` (`@Service`, `@Transactional`), constructor takes the two repositories, `Clock`,
   `@Value("${llm.model}") String model`:
   - `SaveResult saveMultipleChoice(Seniority level, List<BankItem> items)` and `saveCoding(...)` where the inputs
     are two new public records in `bank`: `McItem(String group, String kind, boolean asksWhatIsWrong, String topic,
     String scenario, String code, String question, List<String> options /* correct first, then 3 wrong */,
     String explanation, boolean verifiedByRun)` and `CodingItem(String pattern, GeneratedAssessment.CodingQuestion
     question)`. (The correct answer is `options.get(0)`: no shuffled index is stored.)
   - `record SaveResult(int saved, int duplicates)`. Per item: exact hash exists -> duplicate; near-duplicate -> duplicate;
     coding with fewer than 3 tests -> skipped (not counted, the generator already filters); catch
     `DataIntegrityViolationException` per item (unique race) -> duplicate; never throw for one bad item; log INFO per
     batch ("Saved 3 of 4 mc questions for MID story"). Each `save...` call is one transaction.
   - `BankStats stats()`: public record tree used by the controller (see contract), all three levels always present
     with zero counts, topics and patterns sorted by count descending then name; excludes `retired`; `retired` total
     reported separately.
   - `int count(Seniority, String cell)` helpers for the balancer: `Counts counts()` returning, per level, mc by group
     and coding counts in one pass.
6. `BankController` (`@RestController @RequestMapping("/api/bank")`): `GET /stats` only in this phase.
7. `learning/EnumCheckConstraints.COLUMNS`: add `bank_mc_questions.seniority` and `bank_coding_questions.seniority`
   (entry table name must equal the `@Table` name).

**Tests** (`src/test/java/interviewer/inw/bank/`):
- `ContentHashTest`, `NearDuplicatesTest` (identical, reworded 0.8 -> similar, different -> not).
- `QuestionBankTest` (`@SpringBootTest` with the in-memory H2 properties used by `InterviewerApplicationTests`,
  `@Transactional`): saved rows round-trip (wrong answers, examples, test cases, harness); exact duplicate saved once;
  near duplicate rejected; the same text for another level is also a duplicate (the hash has no level: global
  uniqueness); coding with 2 tests not saved; counts per level/group/topic/pattern; retired excluded;
  a failing item does not block the others.
- `BankControllerTest` (MockMvc or direct call like the other controller tests): 200 with zeros on an empty bank;
  JSON has none of `harness`, `referenceSolution`, `testCases`, `correctAnswer`.

**Done when**: tests green, `InterviewerApplicationTests` still starts (new tables created), `EnumCheckConstraintsTest`
updated and green. **README** (backend): one line under Features: "A question bank stores checked questions in the
database (see Settings -> Generation)." (completed in phases C2 and E).

---

## Phase B. Usage monitoring in the LLM layer (backend only)

Goal: every model call feeds a `UsageMonitor`; error types are distinguishable. Depends on nothing (can precede A).

**Create** in `src/main/java/interviewer/inw/llm/`:
1. `UsageMonitor` (`@Component`, thread-safe, constructor `(Clock, @Value("${llm.usage.estimate-budget-usd-5h:0}")
   double budgetUsd)`):
   - `void observeRateLimit(JsonNode info)`: tolerant parser. Accept (a) a top-level object with `rateLimitType`
     (`five_hour`, `seven_day`, `seven_day_opus`, `seven_day_sonnet`, `overage`...) and `utilization` (number, fraction),
     `resetsAt` (epoch **seconds**), `status`; (b) any child object under a key named like a window
     (`five_hour`, `seven_day*`, or inside a `windows`/`unifiedWindows` object or array) with the same fields. If
     `utilization` is missing but `surpassedThreshold` is a number, use it as a lower bound; if `status` is `rejected`
     use 1.0. Anything unreadable is ignored (DEBUG log, never the raw JSON at INFO).
   - `void recordCost(double totalCostUsd)`: appends (now, cost) for the estimate; drops entries older than 5 h.
   - `Snapshot snapshot()`: record `Snapshot(Source source, double highest /* fraction */, String blockingWindow,
     List<Window> windows, Instant observedAt)`; `Window(String name, double utilization, Instant resetsAt, String
     status, Instant observedAt)`. Windows whose `resetsAt` is before `clock.instant()` are dropped. Source rules as in
     section 1. `highest` is the max over the watched windows (`llm.usage.windows`, default `five_hour,seven_day`),
     or the estimate when source is `ESTIMATE`, or NaN/-1 when `NONE`.
   - `boolean sawCliObservation()` for the one-time INFO log: "Usage gauge: Claude Code reports utilization (five_hour
     0.42)".
   - `static UsageMonitor disabled()` for tests that do not care.
2. `LlmUsageLimitException`, `LlmRateLimitedException`, `LlmNotSignedInException` (extend `LlmException`, same
   user-safe messages as today).

**Change** `llm/LlmClient.java`:
- New constructor parameter `UsageMonitor` (the `@Autowired` one; the existing package-private/test constructors keep
  their signatures and get `UsageMonitor.disabled()`).
- Property `llm.usage.stream` = `auto` (default) | `off`. `auto`: run with `--output-format stream-json --verbose`
  and parse stdout as lines of JSON (new package-private `StreamResult parseStream(String stdout)`): collect every
  `rate_limit_event`'s `rate_limit_info` into the monitor; the **last line with `"type":"result"`** is the object
  that `parse()` already understands today (same fields), so everything after it (`answer()`, errors, retries, usage
  log line) stays unchanged. `off` keeps `--output-format json`.
- **Safe fallback (important)**: if in `auto` mode the process exit code is 0 but stdout holds no `result` line, log
  one WARN, switch a `volatile boolean streamBroken` to true, and run that same request again in `json` mode (this
  costs one extra call, once); every later call uses `json`. If `result` has `total_cost_usd`, call
  `monitor.recordCost(...)` (also in `json` mode).
- Error classes: `isUsageLimit` -> `LlmUsageLimitException`; 429 after the retries -> `LlmRateLimitedException`;
  not-signed-in -> `LlmNotSignedInException`. `failed(...)` builds the right subclass; messages unchanged.
- stdout can now be larger (one line per event); `ProcessCommandRunner` has no output cap on stdout? Check; if it
  caps, raise the cap for this use. Do not log stream lines.
- `application.yaml`: under `llm:` add commented `usage:` with `stream: auto`, `windows: five_hour,seven_day`,
  `estimate-budget-usd-5h: 0` ("0 = no estimate; set a dollar figure that corresponds to your 5-hour allowance").

**Tests** (`LlmClientTest`, new `UsageMonitorTest`, with the existing fake `CommandRunner`):
- Fixture stream: `system` init line, a `rate_limit_event` with `rateLimitType: five_hour, utilization: 0.42,
  resetsAt: <future epoch s>`, an `assistant` line, a final `result` line with `structured_output`: `chat` returns the
  structured output, `snapshot()` shows source CLI, five_hour 42%, `resetsAt` as an `Instant`.
- A second fixture shaped as per-window entries (`five_hour` 0.81 and `seven_day` 0.30) -> highest 0.81, blocking
  window `five_hour`; `allowed_warning` with only `surpassedThreshold: 0.75` -> lower bound 0.75; `rejected` -> 1.0.
- A window whose `resetsAt` is in the past is ignored (`MutableClock`); source falls back to NONE or ESTIMATE.
- Estimate: budget 10 and costs 2.0 + 3.0 -> 50%; entries older than 5 h dropped.
- Malformed `rate_limit_event` ignored, call still succeeds. Stream with exit 0 and no `result` line -> one retry
  in `json` mode, later calls use `json` (assert the command line of the second and third call).
- Usage-limit text -> `LlmUsageLimitException`; 429 x3 -> `LlmRateLimitedException`; not signed in ->
  `LlmNotSignedInException`; all still `LlmException`.
- All existing `LlmClientTest` / `CutOffRetryTest` / `AssessmentGeneratorFlowTest` tests stay green (they either use
  `off` or the new JSON-lines parsing of a single `result` line: a stdout that is a single JSON object without
  `type` must still be accepted as the result, so old fixtures keep working).

**Done when**: tests green; one INFO line at the first observation names the source. **Risk to check by hand** (user,
once): the manual command in section 1; and one normal assessment generation still works (stream mode or its fallback).

---

## Phase C. Batch generator and bank job (backend only)

Depends on A and B.

### C1. `assessment` package: checked batches (reuse, no new prompts)

Everything uses existing prompts and schemas; **no text is added to any prompt**.

1. `QuestionReviewer.review` returns `Optional<List<List<String>>>`: empty when the call failed or was incomplete
   (callers that do not care use `.orElseGet(() -> noFlags(n))`). Existing callers (`improve`) keep today's behaviour.
2. Extract from `AssessmentGenerator.improve()` the part that collects problems into a package-private method
   `Findings find(Seniority, QuestionPlan, MultipleChoiceSet, GenerationProgress)` returning `record
   Findings(Map<Slot, List<String>> problems, Map<Slot, SnippetVerifier.Verdict> verdicts, boolean reviewCompleted)`
   (rules, soft problems, snippet verdicts, review). `improve()` calls it and then does what it does now (rewrite, swap
   fallback). Behaviour of `generate(...)` must not change: all existing generator tests stay green untouched.
3. New public record `assessment/GeneratedBatch(Seniority level, Kind kind, int written, List<CheckedQuestion> mc,
   List<CheckedCoding> coding)`; `Kind` = `STORY, CODE, CONCEPT, CODING`; `CheckedQuestion(String group, String kind,
   boolean asksWhatIsWrong, String topic, String scenario, String code, String question, String correctAnswer,
   List<String> wrongAnswers, String explanation, boolean verifiedByRun)` (no shuffling: correct answer kept apart, the
   consumer decides order); `CheckedCoding(String pattern, GeneratedAssessment.CodingQuestion question)`.
   Written as plain records in `assessment` (bank depends on assessment, never the reverse).
4. New public method `AssessmentGenerator.generateBatch(Seniority, GeneratedBatch.Kind, GenerationProgress)`:
   - STORY/CODE/CONCEPT: `QuestionPlan.random(...)`, `writeGroup(...)` for that group only, `MultipleChoiceSet.of` with
     the other groups empty, `withoutRealNames`, then `find(...)`. Keep exactly the questions with **no problems and
     `reviewCompleted`** (and for code questions, verdict not MISMATCH; `verifiedByRun` = verdict MATCH). Anything else
     is dropped (counted in `written - mc.size()`). If the review did not complete, **nothing** is kept (empty batch,
     reported as a failed review through `GeneratedBatch.reviewFailed()`), because unreviewed is not checked. If
     `reviewEnabled` is false throw `IllegalStateException` (the service checks `isReviewEnabled()` before starting).
   - CODING: `startCoding`-like path calling `writeCoding(seniority, plan, new CountDownLatch(1))` on the calling
     thread (no `GenerationParts`), keep the questions with >= `MIN_TESTS` tests and >= 2 distinct expected outputs
     (the existing `buildTests` outcome: empty list = AI-review-only = dropped); `pattern` from the plan's
     `CodingPlan` (see C1 item 5).
   - Progress stages reported: `WRITING_QUESTIONS` / `CHECKING_QUESTIONS` / `REVIEWING` / `WRITING_CODING` /
     `TESTING_CODING` through the given callback (it may throw `GenerationCancelledException`; pass it through every
     catch as the existing code does).
   - `public boolean isReviewEnabled()`.
5. `CodingPatterns`: each pattern gets a short stable name (list in `feature-plan.md` phase 5 item 1, junior: "Running
   value", "String manipulation", "Hash map counting", "Two pointers", "Stack", "Prefix sums", "Sort and scan",
   "Integer math"; mid: "Sliding window", "Binary search", "Grid BFS/DFS", "Intervals", "Top-k heap", "1D dynamic
   programming", "Backtracking", "Hash map with prefix sums"; senior: "2D dynamic programming", "Dijkstra",
   "Topological sort", "Union-find", "Monotonic stack", "Binary search on the answer", "Trie", "Greedy with priority
   queue"): `record CodingPattern(String name, String description)`; `QuestionPlan.CodingPlan(String difficulty,
   CodingPattern pattern)`; `describeCoding` uses `pattern.description()` so the **prompt text is unchanged**. This is
   items 1-2 of phase 5; when phase 5 is built later it must not redo them. Fix the tests that build `CodingPlan`.
6. Tests (`AssessmentGeneratorFlowTest`-style fake LLM, `QuestionReviewerTest.FakeLlm`):
   - STORY batch of 3 clean questions with a clean review -> 3 kept, exactly **2 model calls** (write, review), no
     rewrite call even when one question is flagged: the flagged one is dropped and the other two kept.
   - Review call fails -> `mc` empty and `reviewFailed` true; review disabled -> `IllegalStateException`.
   - CODE batch: a wrong-key snippet (MISMATCH) is dropped; a MATCH has `verifiedByRun`.
   - CODING batch: 2 questions, one without tests dropped, pattern name equals the plan's; calls: exactly 1.
   - Cancel thrown from the progress callback stops it and is not swallowed.
   - Existing `generate()` tests unchanged and green.

### C2. `bank` package: the job

1. Make `GenerationJobs.backlog()` `public`. Nothing else in `GenerationJobs` changes.
2. New files in `bank/`:
   - `BankRunOptions(List<Seniority> levels, Integer targetMcPerLevel, Integer targetCodingPerLevel, boolean
     acknowledgeNoGauge)`.
   - `BankRunState` (enum `IDLE, RUNNING, STOPPING, STOPPED, COMPLETED, FAILED`), `BankStopReason` (enum `USER,
     USAGE_THRESHOLD, USAGE_LIMIT, TARGET_REACHED, TOO_MANY_FAILURES, LLM_UNAVAILABLE`), `BankPhase` (enum
     `WAITING_FOR_CANDIDATE, BACKING_OFF, WRITING, CHECKING, REVIEWING, TESTING, SAVING`).
   - `BankPlanner` (pure, unit-tested): `Optional<Cell> next(Counts counts, List<Seniority> levels, Integer
     targetMc, Integer targetCoding, Random random)` implementing decision 4 and 5; `Cell(Seniority, Kind)`.
   - `BankGenerationService` (`@Service`): constructor takes `AssessmentGenerator`, `QuestionBank`, `UsageMonitor`,
     `GenerationJobs`, `GradingService`, `LlmClient`, `Clock`, and `@Value` for `bank.generation.*` (see config).
     Package-private constructor with an `ExecutorService` and a `Sleeper` for tests.
     - `Status start(BankRunOptions)`: throws `BankStartException(HttpStatus-like code, message)` for: already
       running (409), review disabled (409), usage already >= threshold with a current observation (409, includes
       `resetsAt`), no gauge and no acknowledgement (409 `code: NO_GAUGE`), `bank.generation.enabled` false (403);
       calls `llmClient.checkAvailable()` first (502 through the existing `LlmException` handler).
     - `Status stop()`: sets STOPPING and interrupts the job thread; idempotent when nothing runs.
     - `Status status()`: snapshot, built under one lock; never blocks on the job thread.
     - Loop (job thread): until stopped: (1) check threshold/hard stop from `UsageMonitor.snapshot()`; (2)
       `planner.next(...)` -> none = COMPLETED; (3) `generator.generateBatch(level, kind, progress)` with a progress
       callback that maps stages to `BankPhase`, **waits while candidate work is queued** (decision 7) and throws
       `GenerationCancelledException` when the stop flag is set; (4) `bank.save...`, update counters (`batches`,
       `mcSaved`, `mcRejected` = written - kept, `duplicates`, ...); (5) failures per decision 9, using the new
       exception subclasses; an interrupt without the stop flag (shutdown) ends quietly. `@PreDestroy` shuts the
       executor down.
     - Hard stop: a daemon watcher is not needed: `UsageMonitor` exposes `addListener(Consumer<Snapshot>)`; the service
       registers one that interrupts the job thread when `highest >= hard-stop` (reason `USAGE_LIMIT`).
   - `BankController` (extend phase A's): `GET/POST/DELETE /api/bank/generation` (contract below). Maps
     `BankStartException` to its status and `LlmException` to 502 with `{"message"}`; `@ExceptionHandler` local to the
     controller, like `GenerationController`.
3. `application.yaml`:
```yaml
bank:
  generation:
    # Lets the Settings page start the question-bank generator. It uses your Claude quota.
    enabled: true
    usage-threshold: 0.90   # stop after the batch that reaches this fraction of the highest watched window
    hard-stop: 0.95         # stop at once (the running call is cancelled)
    max-consecutive-failures: 5
    backoff-initial: 30s
    backoff-max: 5m
```
4. **Tests** (`bank/BankGenerationServiceTest`, fake `AssessmentGenerator` subclass or the fake-LLM generator,
   `MutableClock`, a controllable executor and a no-wait sleeper; `BankPlannerTest`; `BankControllerTest`):
   - **Saves as produced**: three batches -> rows after each batch (check repository counts between batches).
   - **Usage stop**: monitor snapshot jumps to 0.82 after batch 2 -> state `STOPPED`, reason `USAGE_THRESHOLD`, exactly
     2 batches saved, no third call. Window at 0.79 -> continues. Observation past its `resetsAt` -> ignored.
   - **Hard stop**: snapshot 0.96 during a batch -> the job thread is interrupted, reason `USAGE_LIMIT`, nothing from the
     interrupted batch saved.
   - **Stop button**: `stop()` while a fake call blocks -> interrupted, `STOPPED`/`USER`, thread ends, no further call;
     calling `stop()` twice is harmless; start again after STOPPED works.
   - **De-dup**: the fake returns the same questions twice -> second batch `duplicates` = N, saved 0, rows unchanged.
   - **Priority / yield**: with `GenerationJobs.backlog()` (mock) = 1 the job waits (phase `WAITING_FOR_CANDIDATE`, no
     model call) and goes on when it drops to 0; same for `GradingService.backlog()`.
   - **Errors**: one failure -> backoff then success resets the counter; 5 in a row -> `FAILED`/`TOO_MANY_FAILURES`
     with the last message; `LlmUsageLimitException` -> `STOPPED`/`USAGE_LIMIT` at once; `LlmNotSignedInException` ->
     `FAILED` at once.
   - **Targets**: `targetMcPerLevel = 3` and `targetCodingPerLevel = 2` for JUNIOR only -> after the cells fill, `COMPLETED`
     with `TARGET_REACHED`; a level already at target is skipped.
   - **Start refusals**: running -> 409; review off -> 409; threshold already exceeded -> 409 with `resetsAt`; no gauge
     without acknowledgement -> 409 `NO_GAUGE`; disabled -> 403; no level / unknown level / target < 1 -> 400.
   - `BankPlannerTest`: picks the emptiest cell relative to size (story 3, code 3, concept 4, coding 2), rotates levels,
     respects targets and level selection, ties vary with the random seed.
   - `InterviewerApplicationTests` still green (no thread starts at startup).

**Done when**: all tests green; by hand (user): Settings -> Start with the 2-minute smoke run in phase E's checklist.

---

## Contract (fixed now; phases C2 and E both build to it)

All endpoints need a signed-in user (401 otherwise, the existing entry point). Errors are `{"message": "..."}` with an
optional `code`. Times are epoch milliseconds; percentages are whole numbers 0-100 (rounded from the fraction).

### `GET /api/bank/generation` -> 200 `BankGenerationStatus` (always; `state: "IDLE"` when nothing ran since startup)
```json
{
  "state": "RUNNING",
  "phase": "REVIEWING",
  "stopReason": null,
  "message": null,
  "options": {"levels": ["junior", "mid"], "targetMcPerLevel": null, "targetCodingPerLevel": null},
  "startedAt": 1766100000000,
  "finishedAt": null,
  "serverNow": 1766100123456,
  "current": {"level": "mid", "levelLabel": "Mid-Level", "kind": "CODE"},
  "run": {"batches": 7, "failedBatches": 1, "mcSaved": 14, "codingSaved": 2, "mcRejected": 5,
          "codingRejected": 0, "duplicates": 1, "consecutiveFailures": 0},
  "lastError": {"message": "Claude took too long to answer ...", "at": 1766100100000},
  "usage": {
    "source": "CLI",
    "thresholdPercent": 80,
    "highestPercent": 63,
    "blockingWindow": null,
    "observedAt": 1766100120000,
    "windows": [
      {"window": "five_hour", "label": "5-hour session", "usedPercent": 63, "resetsAt": 1766110000000, "status": "allowed"},
      {"window": "seven_day", "label": "Weekly", "usedPercent": 21, "resetsAt": 1766600000000, "status": "allowed"}
    ]
  }
}
```
- `state`: `IDLE | RUNNING | STOPPING | STOPPED | COMPLETED | FAILED`. `phase` (only while RUNNING or STOPPING):
  `WAITING_FOR_CANDIDATE | BACKING_OFF | WRITING | CHECKING | REVIEWING | TESTING | SAVING`, else null.
- `stopReason` (only when STOPPED, COMPLETED, FAILED): `USER | USAGE_THRESHOLD | USAGE_LIMIT | TARGET_REACHED |
  TOO_MANY_FAILURES | LLM_UNAVAILABLE`. `message` is the user-safe sentence for it, e.g. "Stopped: Claude usage reached
  82% of the 5-hour session (limit 80%). It resets at 14:10." (the time is formatted by the page from `resetsAt`).
- `options`, `startedAt`, `run`, `current` are null when `state` is `IDLE`. `current` is null when waiting between batches.
- `usage.source`: `CLI | ESTIMATE | NONE`. With `NONE`: `highestPercent` null, `windows` empty. With `ESTIMATE`:
  `windows` has one entry `{"window": "estimate", "label": "Estimate from this app's own use", ...}`.
- `usage` is present in every response (also `IDLE`), so the page can show the gauge before Start.

### `POST /api/bank/generation`
Request: `{"levels": ["junior","mid","senior"], "targetMcPerLevel": null, "targetCodingPerLevel": null,
"acknowledgeNoGauge": false}` (levels required, 1-3 distinct values from `junior|mid|senior`; targets null or 1-10000).
- **202** `BankGenerationStatus` (state RUNNING). 
- 400 `{"message": "Choose at least one level."}` / unknown level / target out of range.
- 403 `{"message": "Question generation is switched off on this server (bank.generation.enabled)."}`
- 409 already running: `{"message": "The generator is already running.", "code": "ALREADY_RUNNING"}`;
  review off: `"code": "REVIEW_DISABLED"`; usage: `{"message": "Claude usage is at 83% (limit 80%). It resets at ...", "code":
  "USAGE_THRESHOLD", "resetsAt": 1766110000000}`; no gauge: `"code": "NO_GAUGE"`, message "No Claude usage figure is
  available, so the generator cannot stop at 80%. Confirm to run it anyway; it still stops when Claude reports the limit."
- 502 the `claude` command is missing or does not start (existing message).

### `DELETE /api/bank/generation`
- **202** `BankGenerationStatus` with `state: "STOPPING"` when a run was active (the status turns `STOPPED` within a
  few seconds, the running `claude` call is killed); **200** the current status when nothing is running (idempotent).

### `GET /api/bank/stats` -> 200
```json
{
  "total": 134, "totalMc": 120, "totalCoding": 14, "retired": 0,
  "levels": [
    {"level": "junior", "levelLabel": "Junior", "mc": 40, "coding": 6,
     "groups": {"story": 12, "code": 12, "concept": 16},
     "topics": [{"topic": "Collections", "count": 6}],
     "patterns": [{"pattern": "Stack", "count": 2}]},
    {"level": "mid", "...": "..."}, {"level": "senior", "...": "..."}
  ]
}
```
Always three levels in order junior, mid, senior; no question text, answers, harness or tests anywhere.

---

## Phase E. Settings -> Generation (frontend only)

Depends on the contract above (can be built while phase C2 is being built; merged after C2 is reviewed). Owner:
frontend-subagent, files under `src/main/resources/static/` only, plus one README line.

**Files**
- New `js/components/GenerationSettings.js`: global `const GenerationSettings` (template string, like the other
  components). Used inside Settings, so it has no navbar.
- `js/components/SettingsComponent.js`: register `GenerationSettings` in `components` and render
  `<generation-settings></generation-settings>` under the Account section (before the Back button). Update the
  subtitle to "Your account and the question bank". Keep the file otherwise unchanged.
- `index.html`: `<script src="/js/components/GenerationSettings.js"></script>` **before** `SettingsComponent.js`.
  No route change (`/settings` exists), no `SpaController` or `SecurityConfig` change.
- `css/style.css`: `.generation-grid`, `.usage-meter`, `.status-chip` variants, `.stat-table`; use existing CSS
  variables, buttons `.btn`, sections `.info-section`; reuse `.sr-only`.

**Behaviour**
- On `created`: `GET /api/bank/generation` and `GET /api/bank/stats`. Poll status every 3 s while `RUNNING` or
  `STOPPING`, every 15 s otherwise (and not at all while `document.hidden`); stats every 15 s while running and once
  after the state leaves RUNNING. `beforeUnmount` clears every timer and listener. A 401 clears `localStorage` and goes
  to `/login`, as the other pages do.
- Section `<section class="info-section" aria-labelledby="gen-heading"><h3 id="gen-heading">Generation</h3>`:
  1. Intro (two sentences): "Generates multiple-choice and coding questions in the background and saves the ones
     that pass every check in the question bank. It uses your Claude usage and stops at 80% of the limit, or when you
     press Stop."
  2. **Start form** (shown unless running): `<fieldset><legend>Levels</legend>` three native checkboxes Junior, Mid,
     Senior (all checked by default, at least one required); two optional number inputs with labels "Stop after N
     multiple-choice questions per level (leave empty to run until stopped)" and the same for coding questions
     (`min=1`, `max=10000`, `inputmode="numeric"`); button **Start generating** (`.btn .btn-primary`). Disabled while
     the request is in flight (show "Starting...").
  3. **While running**: button **Stop** (`.btn .btn-danger` or the closest existing class), shown instead of Start; on
     click it calls `DELETE`, shows "Stopping..." and disables itself. After Start succeeds move focus to Stop (`$refs`
     + `$nextTick`); after the run ends move focus to the status text, not to a vanished button.
  4. **Status block** (`aria-live` rules below): a state chip ("Running", "Stopping", "Stopped", "Finished",
     "Failed", "Not running") plus the phase text ("Writing questions for Mid, code", "Checking", "Reviewing",
     "Waiting for a candidate's assessment to finish", "Retrying in a moment after an error"), the elapsed time
     `m:ss` computed from `startedAt` and `serverNow` offset (like the assessment timer, no local-clock dependence),
     counters (saved: N multiple choice, N coding; rejected by the checks; duplicates skipped; batches), the last
     error text when `lastError` is set, and, when stopped, the reason sentence from `message` (for
     `USAGE_THRESHOLD`/`USAGE_LIMIT` add "You can start it again after the reset at {time}"; format the time with
     `toLocaleTimeString`).
  5. **Usage**: heading "Claude usage"; per window a `<progress max="100" :value="usedPercent" :aria-label="label">`
     with text "63% of the 5-hour session, resets 14:10" and a visible marker line at the threshold (text "stops at
     80%"). `source: ESTIMATE` shows the note "Estimated from this app's own use; set `llm.usage.estimate-budget-usd-5h`.";
     `source: NONE` shows "No usage figure available yet. It appears after the first batch." and, if Start returns
     409 `NO_GAUGE`, a `role="alert"` box with the message and a button **Run without a gauge** that repeats the POST with
     `acknowledgeNoGauge: true`.
  6. **Bank contents**: a table (caption "Questions in the bank"), rows Junior/Mid/Senior and Total, columns Multiple
     choice, Coding, plus the story/code/concept split in the multiple-choice cell as "40 (12/12/16)"; below it a
     `<details><summary>By topic and pattern</summary>` with a table per level of topic counts and pattern counts.
     Empty bank: "The bank is empty. Press Start generating."
- **Errors**: 400/403/409/502 show the server's `message` in a `role="alert"` box above the form (same style as the
  assessment page error box); network error "Could not reach the server. Please try again." Never show raw JSON.
- **Accessibility (consistent with phase 2)**: native controls only (checkbox, number input, button, progress, table
  with `<caption>`/`<th scope>`); the counters update silently, and **one** visually hidden
  `<div class="sr-only" role="status" aria-live="polite">` announces only state changes ("Generation started",
  "Generation stopped: usage reached 82%", "Generation failed: ..."), never the 3-second counter ticks; focus rings via
  the existing `:focus-visible` rules; colour is never the only signal (chips have text).
- Loading state: "Loading..." in the section until the first status arrives; error state: alert with "Retry".

**README** (frontend-subagent, same phase): Features: "Settings -> Generation builds a question bank in the background
(multiple-choice and coding questions that passed every check), stops at 80% of your Claude usage or when you press
Stop, and shows what is in the bank."

**Checklist for the reviewer and the user (by hand; there is no JS test runner):**
- Start with all levels: chip "Running", elapsed time ticks, counters grow after the first batch (2-5 minutes).
- Stop: chip "Stopping" then "Stopped", `claude` processes gone (Task Manager), Start is available again.
- Candidate starts an assessment while the bank runs: the page shows "Waiting for a candidate..." between batches and
  the candidate's generation is not slower than one call.
- Set `bank.generation.usage-threshold: 0.01` for a test run: the job stops after the first batch with the usage reason.
- Refresh the page while running: state restored from the server. Restart the app: state "Not running", counts remain.
- Keyboard only: all controls reachable in order; Screen reader announces state changes once.
- `processResources` succeeds.

---

## Order and parallelism

1. **A** (storage), then **B** (usage), then **C1** and **C2** (generator then job): backend-subagent, in that order, each
   reviewed by manager-subagent before the next. A and B are independent, so their order can be swapped.
2. **E** (frontend) can start as soon as this contract is accepted and run beside C1/C2 (no shared files); it is merged
   after C2 is reviewed and the real endpoints exist.
3. After E: manager-subagent final review, then ARCHITECTURE.md entries (below) and PROGRESS.md.

## Risks

- **Usage gauge is unverified on the real CLI** (section 1): the app works in three honest modes (`CLI`, `ESTIMATE`,
  `NONE`) and says which one it is in. Until the user runs the one-time check, expect `NONE` or `ESTIMATE`. The first
  real run must be watched.
- Switching all calls to `stream-json` could break the structured-output path on this CLI version; the fallback
  runs the request once more in `json` mode and stays there, so the worst case is one extra call. Check the first real
  generation by hand.
- **Cost**: every batch is about 2 calls; a bank of 3 levels x (40 questions + 6 coding) takes roughly 40 batches. With
  no target the job runs until 80% of the window: it can use most of the user's 5-hour allowance on purpose.
- The bank holds reference solutions and hidden tests in the database (readable by anyone with DB access). Nothing in
  the API returns them (tests assert it).
- Review quality is Claude's own; `retired` allows switching a bad question off by SQL. Questions from one batch share
  a model context, so near-duplicates across batches are caught by the Jaccard check, but similar ideas still occur.
- A candidate's call can wait for one in-flight bank call (up to the call's duration, a few minutes at worst).
- Cancelling does not prove Anthropic stops counting the request (already an open item in ARCHITECTURE.md section 10).
- Any signed-in user can start the job (no roles). Switch off with `bank.generation.enabled: false`.
- `ddl-auto: update` creates the new tables; if the PostgreSQL user lacks DDL rights, the app fails at startup (same as today).

## ARCHITECTURE.md (record after the phases land; text prepared now)

- Section 3: `bank` row (`QuestionBank`, `BankGenerationService`, `BankPlanner`, `BankController`, entities `BankMultipleChoice`,
  `BankCodingQuestion`, `JsonColumns`, `ContentHash`, `NearDuplicates`); `llm` row: `UsageMonitor`, the three exception
  subclasses; `assessment` row: `GeneratedBatch`, `generateBatch`, `Findings`. Dependency direction `bank -> assessment, llm,
  grading`.
- Section 4: new "4.6 Question bank generation" (batch loop, checks, stop rules, yield, errors). Section 5: the four
  endpoints. Section 6: the two tables. Section 7: `GenerationSettings.js` in the load order before `SettingsComponent`.
  Section 8: usage rules (observations, threshold, hard stop). Section 9: `bank.generation.*`, `llm.usage.*`. Section 10:
  gauge unverified until the manual check; in-memory run; no auto-resume.
- Decision entry:

**2026-12-19: A question bank is filled by a background generator that watches Claude usage.**
- Decision: Settings -> Generation starts `BankGenerationService`, a separate single-thread job that writes one group
  of questions per batch (3 story, 3 code or 4 concept multiple-choice questions, or 2 coding questions) for the
  level whose cell is emptiest, checks them (rules, snippet run, blind review, hidden tests) without rewriting, and
  saves only the questions that pass, de-duplicated by content hash and word overlap, into `bank_mc_questions` and
  `bank_coding_questions`. It stops by itself when the highest watched Claude window (5-hour or weekly) reaches 80%
  (checked between batches; 95% or a usage-limit error cancels the running call), when its targets are reached, after
  five failed batches in a row, or when the user presses Stop. It waits between calls while a candidate's generation or
  grading is queued and uses one `claude` process at a time. Usage comes from the CLI's own `rate_limit_event`
  messages (`--output-format stream-json --verbose`), with a labelled estimate from `total_cost_usd` and a "no gauge"
  mode. Runs live in memory and never resume after a restart. Any signed-in user may start it.
- Reason: the user wants a growing bank of checked questions (phases 6 and 7 of the feature plan) without spending
  more than a set share of the Claude subscription.
- Alternatives rejected: saving only as a side effect of candidate generation (slow, one assessment at a time, no
  control); rewriting flagged questions (extra calls, rewritten questions are unreviewed); the status line, `/usage` or
  Anthropic's usage endpoint (interactive only, or needs the OAuth token); counting this app's tokens as the main gauge
  (cannot see other Claude Code use on the same account); a scheduler that restarts the job (surprising spend);
  generating whole assessments per iteration (loses work when stopped, wastes the review on unbalanced groups).
- Limits: the rate-limit event shape was read from the CLI's embedded documentation, not from a live run; the first
  real run must confirm it. Cancel does not prove Anthropic stops counting. The gauge is empty until the first
  response after a restart.

## README lines (backend-subagent, end of phase C2; frontend adds its own in phase E)

- Features: "Question bank: a background generator (Settings -> Generation) writes and checks questions and stores them in the database. It stops at 80% of your Claude usage, at a target you set, or when you press Stop."
- Configuration: "`bank.generation.*` (threshold, failure limits) and `llm.usage.*` (usage gauge: stream parsing, windows, optional dollar budget estimate) in `application.yaml`."
