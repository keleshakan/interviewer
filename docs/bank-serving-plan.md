# Serving candidates from the question bank: plan (2026-12-20)

Author: manager-subagent. Builds on `docs/question-bank-plan.md` (the bank is filled; this plan is the consumer side) and
phase 7 "D2" of `docs/feature-plan.md`, which it replaces in scope: **no pre-generation and no `AssessmentStore`
interface of the old phase 6** (the bank tables exist now, and the live path does not save to the bank).

Problem: `GenerationJobs.run` always calls `AssessmentGenerator.generate`, so a candidate waits minutes even when the
bank (`bank_mc_questions`, `bank_coding_questions`) holds enough checked questions.

Rules for everybody: nobody starts the app, nobody makes a real model call, only backend-subagent runs Gradle
(`./gradlew.bat test --tests "interviewer.inw.*" processResources -q`). Backend-subagent owns `src/main/java/**`,
`src/test/**`, `src/main/resources/*.yaml`, `README.md`; frontend-subagent owns `src/main/resources/static/**`.

---

## 0. Facts checked in the code (2026-12-20)

- `GenerationJobs.start(level, currentJobId)` queues `GenerationJob` (source always `GENERATED`); `run()` calls
  `generator.generate(level, job::stage)`; `claim(id)` hands the result out once; `AssessmentController.start` calls
  `claim`. The job does not know the user: `GenerationController.start` has no `Principal`.
- `GenerationStatus.source` is `GenerationJob.Source` (only `GENERATED`). **The frontend never reads `source`**
  (`grep` of `AssessmentComponent.js`: not used). `POST /api/assessment/generation` already returns the status; the page
  handles a `DONE` status straight from the POST (`onGenerationStatus`, line ~639) and shows the "ready" box, so an
  instantly finished job needs no flow change.
- `recordDuration` feeds `typicalSeconds` ("usually about N minutes"). Bank jobs (0 s) must not be recorded.
- Live order of the ten questions = `AssessmentGenerator.mix(stories, code, concept)` = `alternate(alternate(code,
  concept), stories)` = C1,S1,K1,S2,C2,S3,K2,C3,K3,K4 (`AssessmentGeneratorFlowTest.ORDER`). Options are shuffled by
  `shuffleOptions` after `withoutRealNames`.
- **Real names are already replaced before saving**: `multipleChoiceBatch` runs `withoutRealNames` on every question
  before `find`/saving (`AssessmentGenerator` ~line 227), and `toCodingQuestion` applies `RealNames.replace` to a coding
  question's title and description. Serving needs no replacement. (Known limit, unchanged: a coding question's starter
  code and examples are not scanned.)
- Bank rows keep the correct answer apart from the three wrong ones (`BankMultipleChoice.correctAnswer`,
  `wrongAnswers`), group, kind, `asksWhatIsWrong`, topic, `retired`, `timesUsed`, `lastUsedAt`; coding rows keep
  `pattern`, harness, reference solution, tests as JSON `List`s. No setters except `retired`. No bank code reads rows for
  serving yet; `times_used`/`last_used_at` are never written.
- Plan rules to reproduce (`QuestionPlan.random`): 3 story, 3 code, 4 concept; ten different topics out of 11
  (`AssessmentSchema.TOPICS`); kinds different inside a group; code group has at most one what-is-wrong kind (story has
  one such kind, concept none); 2 coding questions with different patterns of the level.
- `bank -> assessment` is the only dependency direction (`bank` imports `Seniority`, `GeneratedAssessment`, ...).
  `assessment` must not import `bank`.

## 1. Decisions

1. **New `assessment.QuestionSource` interface, implemented in `bank`.** `GenerationJobs` calls the interface; the bank
   implements it (`bank.BankQuestionSource`). Keeps `assessment -> bank` out. Rejected: `GenerationJobs` using
   `QuestionBank` directly (cycle); putting selection into `QuestionBank` (already 220 lines: saving and statistics).
2. **Selection** is a pure class `bank.BankAssembler` (no DB, seeded `Random` for tests), fed by light projections
   (id, group, kind, asksWhatIsWrong, topic, timesUsed, seen) loaded with one JPQL constructor-expression query per
   table, so a bank of thousands of rows costs a few ms and no TEXT is read. Only the chosen ids are loaded in full
   (`findAllById`). Rules (all hard): level; not retired; 3 story + 3 code + 4 concept; ten different topics; kinds
   different inside a group; at most one `asksWhatIsWrong` per group; 2 coding questions with different patterns.
   Preference (soft): **two passes**: pass 1 uses only questions this user has not been served; pass 2 allows served
   ones. Inside a pass every list is shuffled and then stably sorted by `timesUsed` ascending (least used first,
   random among equals); a depth-first search over slots in the order code, story, concept (code themes have the
   fewest topics) with a step budget of 20,000 takes the first complete solution. Rejected: global optimisation (a
   min-cost matching is overkill for this size); random-only choice (ignores "least used").
3. **"Seen" record: new table `bank_servings`** (entity `bank.BankServing`): `id`, `user_id` (FK `users`, not null),
   `question_type` varchar(10) (`MC` or `CODING`, plain string: no enum constraint to maintain), `question_id` bigint
   (no FK to the bank tables: bank rows are retired, never deleted), `first_served_at`, `last_served_at`,
   `times_served` int default 1; **unique (user_id, question_type, question_id)**; index on `user_id`. A repeat serve
   updates the row instead of adding one (growth stays at users x questions seen). New table, so `ddl-auto: update`
   needs nothing special; no `EnumCheckConstraints` entry.
4. **Attribution to the user.** `GenerationController.start` gets `Principal principal` (as `AssessmentController.submit`
   does) and passes `principal.getName()` into `GenerationJobs.start(level, username, currentJobId)`; the job stores
   `username` (immutable). `claim` therefore needs no new parameter and `AssessmentController.start` is unchanged.
   A null principal (only possible in tests) means "no bank".
5. **When is it recorded as served: at `claim`, i.e. when the candidate presses Start** (the questions reach the
   browser). `times_used`/`last_used_at` are updated in the same call. A job that is discarded (cancelled, expired,
   tab closed on the ready screen, replaced) burns nothing. The marking is done after the `GenerationJobs` monitor is
   released, in its own transaction; a failure is logged (WARN) and never fails the start. Rejected: marking at pick
   time (burns questions of unstarted assessments), marking at submit (an abandoned assessment has still shown the
   questions).
6. **Instant path.** `GenerationJobs.start` tries a bank-only build *before* queueing (on the request thread: a DB read
   and a small search, milliseconds). If it yields a full assessment the job is created already `DONE` and never
   enters the executor: it does not wait behind other users' live generations, does not take a queue place (so a full
   queue does not block it), does not call `llmClient.checkAvailable()`, is not counted in `busy`/`backlog()` and not in
   `typicalSeconds`. `POST /api/assessment/generation` answers **202** with `status: "DONE"`, `source: "BANK"`, all
   stages `skipped`, `elapsedSeconds: 0`.
7. **Mix of sources, in two steps** (each phase buildable alone; see phases):
   - **v1 (phase 1)**: all or nothing. The bank is used only when it supplies **all 10 multiple-choice and both coding
     questions**, with at most `assessment.bank.max-seen` (default 3) previously served questions among the 12;
     otherwise the live path runs exactly as today.
   - **v2 (phase 3), hybrid by group**: the bank supplies whole groups (story 3, code 3, concept 4, coding 2); the
     missing groups are written live by the existing parallel calls, with the live plan avoiding the bank groups'
     topics (and coding patterns). A group is taken from the bank only if the bank can fill it completely under the
     rules; groups are tried in a fixed priority of value saved (coding, story, code, concept) and the biggest feasible
     subset wins. If no group can come from the bank, the job is simply `GENERATED`. Partial groups are never mixed
     (a group is all bank or all live), because the rules (distinct kinds, one what-is-wrong) are per group and the live
     call writes whole groups.
   Rejected: per-question hybrid (kinds/topics of live and bank questions would have to be planned around each other);
   "bank when 8 of 10 exist" (silly thresholds); filling the missing slots with `generateBatch` (it drops flagged
   questions with no rewrite, so it can return fewer than asked).
8. **Max-seen rule.** If the best selection contains more than `assessment.bank.max-seen` previously served questions
   (v1: of the whole assessment; v2: that group is dropped from the bank side, most-seen group first until within the
   limit), it is not used. Reason: a thin bank must not hand the same candidate the same test again; live generation is
   then the better answer. Default 3, `0` = never repeat a question.
9. **Mapping bank rows to candidate-facing questions** (in `BankQuestionSource`, static and unit-tested):
   - MC: `options` = the 3 wrong answers + the correct one, shuffled with `Collections.shuffle(list, random)` (random
     injected for tests, `ThreadLocalRandom` in production) every time it is served; `correctOptionIndex` =
     index of the correct text in the shuffled list; then
     `new GeneratedAssessment.MultipleChoiceQuestion(topic, scenario, code, question, List.copyOf(options), index,
     explanation)`. Same as `shuffleOptions`.
   - Coding: `new GeneratedAssessment.CodingQuestion(title, difficulty, description, parameterNames, examples,
     constraints, starterCode, harness, referenceSolution, testCases)` from the row, lists copied with `List.copyOf`
     (the session needs serializable immutable lists). Harness, reference and tests live only in this server-side
     object, exactly as with live generation; `AssessmentView` already filters them.
   - Order: `GeneratedAssessment.interleave(stories, code, concepts)` (new `public static <T> List<T>` moved out of
     `AssessmentGenerator.mix/alternate`, which then delegates to it), so the order is identical to live
     assessments. The two coding questions are put in random order.
10. **`GenerationJob`**: `source` becomes mutable and synchronized (`GENERATED` while queued, set to `BANK` at creation of
    an instant job, to `MIXED` or stays `GENERATED` when `run()` knows the build); new `Source` values `BANK`, `MIXED`.
    The job also keeps the server-side `List<QuestionRef>` (`QuestionRef(String type, long id)`, a record in
    `assessment`) of the bank questions in its result, handed out by `claim` for marking and never serialized to a
    view. `GenerationStatus` does not change shape; `source` just takes more values.
11. **Switch and fallback.** `assessment.use-bank` (default `true`; `application.yaml` under `assessment:`). Off: the
    bank is never read. Any `RuntimeException` from the bank read, selection or mapping is caught in the builder: WARN
    "Reading the question bank failed, generating live: <class>" and the live path runs. A failure to *mark* is
    logged and ignored. The build never throws because of the bank.
12. **Logging** (INFO, one line per job): instant `Built a senior assessment from the bank in 38 ms (10 multiple-choice
    and 2 coding questions from the bank, 0 generated, 1 served before)`; live `Prepared a senior assessment in 143 s
    (0 from the bank)` (existing line extended); hybrid `Prepared a senior assessment in 71 s (7 multiple-choice from
    the bank, 3 + 2 coding generated)`.
13. **Interplay with the bank generator.** Candidate generation keeps priority (`BankGenerationService` already waits
    while `GenerationJobs.backlog()` or `GradingService.backlog()` > 0). Instant jobs never raise `backlog()`, so
    they neither delay nor are delayed by the bank run. Serving reduces what a user can still get unseen only through
    `bank_servings` (retired is separate). `GET /api/bank/stats` is unchanged.
14. **Live-generated questions are not saved into the bank in this feature** (needs the question's kind/group carried
    through `generate()`; the bank job already produces checked questions). Say so in the docs; do not build it here.
15. **Frontend**: one optional line, no flow change (the page already handles `DONE` from the POST). Settings stats
    (used/unused counts) are skipped: they need a new stats field and the bank page is not where the question is.

## 2. Contract

No new endpoint. Changes:

- `POST /api/assessment/generation?level=` (unchanged request): when the bank can build the assessment, **202**
  `GenerationStatus` with `status: "DONE"`, `source: "BANK"`, `stages` all `state: "skipped"`, `stageLabel: null`,
  `elapsedSeconds: 0`, `queuePosition: null`, `modelBusy` as today, `message: null`. In that case no 502
  (Claude missing) and no 503 (queue full) can happen. Everything else (400, 409, 502, 503, 200 resume) as in
  `docs/PROGRESS.md`.
- `GET /api/assessment/generation`: `source` is `GENERATED | BANK | MIXED`. A queued or running live job reports
  `GENERATED`, becoming `MIXED` once running if the build uses bank groups (phase 3).
- `POST /api/assessment/start`: unchanged request and response (`AssessmentView`); additionally writes the servings and
  usage counters (server-side only, no change visible in the response).
- Errors unchanged, `{"message": "..."}`. Nothing in any response may contain bank ids, kinds, `asksWhatIsWrong`,
  patterns, harness, reference solution or tests (test below).

---

## Phase 1 (backend): servings, selection, instant bank-only assessments

Depends on nothing. One agent, in this order.

**1a. `assessment` package**
1. `GeneratedAssessment`: add `public static <T> List<T> interleave(List<T> stories, List<T> code, List<T> concepts)`
   (move `alternate` here; same result as today's `alternate(alternate(code, concepts), stories)`).
   `AssessmentGenerator.mix` delegates; existing tests untouched.
2. New `public interface QuestionSource` and `public record QuestionRef(String type, long id)` (type `MC` or `CODING`):
   ```java
   Optional<BankPick> pickFull(Seniority level, String username);   // never throws, empty = use live
   void markServed(String username, List<QuestionRef> refs);         // never throws
   QuestionSource NONE = ...;                                         // pickFull empty, markServed no-op
   ```
   and `public record BankPick(GeneratedAssessment assessment, List<QuestionRef> refs, int seen)`.
3. `GenerationJob`: `Source` gets `BANK`, `MIXED`; `source` and `username` fields (constructor takes `username`);
   `synchronized void completed(GeneratedAssessment, List<QuestionRef>, Source, Instant now)` = QUEUED to DONE at once
   (`startedAt = finishedAt = now`, every stage `skipped`); `take()` stays; add `synchronized List<QuestionRef> refs()`
   (empty after take). Keep `succeed(...)` for live jobs.
4. `GenerationJobs`: constructor gains `QuestionSource` and `@Value("${assessment.use-bank:true}") boolean` (keep the
   existing 5-argument package-private constructor delegating with `QuestionSource.NONE`, so existing tests compile).
   `start(level, username, currentJobId)`: after the resume/other-level handling and **before**
   `llmClient.checkAvailable()`: if `useBank && username != null`, call `source.pickFull` inside a try/catch
   (decision 11); on a hit create the job, `completed(...)`, put it in `jobs`, log decision 12, return `CREATED`. A miss
   continues as today. `recordDuration` and `typicalSeconds` only for jobs whose final source is `GENERATED`.
   `claim(id)`: after the synchronized part (extract the marking out of the monitor), call
   `source.markServed(job.username(), refs)` once, wrapped in try/catch.
5. `GenerationController.start`: add `Principal principal`, pass `principal == null ? null : principal.getName()`.
6. `application.yaml` under `assessment:`:
   ```yaml
   # Build assessments from the question bank (Settings -> Generation fills it) before generating live.
   use-bank: true
   bank:
     # A bank-built assessment may repeat at most this many questions the candidate was already served.
     max-seen: 3
   ```
   `InterviewerApplicationTests` and the other `@SpringBootTest` classes need no new property.

**1b. `bank` package**
1. `BankServing` entity (decision 3), `BankServingRepository` (JPQL only):
   `@Query("select s.questionId from BankServing s where s.user.id = :userId and s.questionType = :type")
   Set<Long> servedIds(...)`; `Optional<BankServing> findByUserIdAndQuestionTypeAndQuestionId(...)`.
2. Light projections: records `McRef(long id, String group, String kind, boolean asksWhatIsWrong, String topic, int
   timesUsed)` and `CodingRef(long id, String pattern, int timesUsed)`; repository methods with
   `select new interviewer.inw.bank.McRef(q.id, q.questionGroup, q.kind, q.asksWhatIsWrong, q.topic, q.timesUsed) from
   BankMultipleChoice q where q.seniority = :level and q.retired = false` (and the coding twin); `findAllById` for
   the chosen ids; two bulk updates `@Modifying @Query("update BankMultipleChoice q set q.timesUsed = q.timesUsed + 1,
   q.lastUsedAt = :now where q.id in :ids")` (and coding).
3. `BankAssembler` (package-private, pure): `Optional<Selection> select(List<McRef> mc, List<CodingRef> coding,
   Set<Long> servedMc, Set<Long> servedCoding, int maxSeen, Random random)`; `Selection(List<Long> story, List<Long>
   code, List<Long> concept, List<Long> coding, int seen)`. Rules and passes of decision 2 and 8; step budget 20,000
   (counter; exhausted = "not found").
4. `BankQuestionSource` (`@Service implements QuestionSource`; constructor: the repositories, `UserRepository`,
   `Clock`, `@Value("${assessment.bank.max-seen:3}")`): `pickFull` loads refs and the served ids of the user
   (`UserRepository.findByUsername`; unknown user = empty), runs the assembler, loads the chosen rows in full, maps
   them (decision 9, a package-private static mapper so the test can inject a seeded `Random`), returns
   `BankPick`. `markServed` runs in one `@Transactional` method: upsert a `BankServing` per ref (catch
   `DataIntegrityViolationException` from a concurrent insert of the same triple and then update), then the two bulk
   updates. Both methods catch `RuntimeException`, log, and return empty / do nothing.
5. `README.md` (backend-subagent, end of the phase): Features line "Assessments are built from the question bank when it
   holds enough checked questions the candidate has not seen, so they start at once; otherwise they are generated live
   as before (`assessment.use-bank`)."

**Tests** (H2 in-memory like `QuestionBankTest`, `AssessmentGeneratorFlowTest` style for the live parts)
- `BankAssemblerTest` (pure): complete bank gives 3/3/4 + 2 with ten different topics, kinds different within each
  group, at most one what-is-wrong per group, two different patterns; 500 random candidates finish within the step
  budget; empty result when only nine topics exist or a group has too few kinds; unseen preferred (a bank with 20 unseen
  and 20 seen picks only unseen); falls back to seen ones when needed and reports `seen`; `maxSeen` 0 rejects any seen;
  least-used preferred (items with `timesUsed` 0 chosen over 5); a fixed seed gives a fixed result, another seed another.
- `BankQuestionSourceTest` (`@SpringBootTest` H2, `@Transactional` where possible): full bank to `pickFull` returns 10 MC
  in the order C,S,K,S,C,S,K,C,K,K (check by group via topics/known questions) and 2 coding; retired never chosen;
  options are a permutation of correct + 3 wrong and `correctOptionIndex` points at the stored correct text, new order
  on two calls with different seeds; harness, reference solution and tests present in the `CodingQuestion`; unknown
  user or empty bank gives empty; `markServed` writes one servings row per ref, bumps `timesUsed` and `lastUsedAt`
  (from `MutableClock`), a second serve updates `timesServed` and keeps one row; two users get independent seen sets
  (user B still sees user A's questions as unseen); a second concurrent `markServed` of the same refs (two threads) ends
  with one row per ref and no exception.
- `GenerationJobsTest`: full bank gives a `DONE` job at once with `source` `BANK`, all stages skipped, executor never
  used, `llmClient.checkAvailable` never called, `backlog()` 0, queue-full state does not matter; empty bank (`pickFull`
  empty) behaves exactly as before; source throwing `RuntimeException` falls back to live; `use-bank=false` never calls
  the source; `claim` calls `markServed` once with the job's user and refs, a second `claim` does not; a discarded job
  (cancel, expiry) never marks; a bank job does not change `typicalSeconds`; two users start at the same time and both
  get `DONE` bank jobs with their own usernames.
- `GenerationControllerTest`: the principal's name reaches `start`; the 202 response of a bank job has
  `status DONE` and `source BANK`.
- Security (`AssessmentControllerTest` or the new source test): the JSON of `AssessmentView` built from a bank pick
  contains none of `harness`, `referenceSolution`, `testCases`, `correctOptionIndex`, `explanation`, `pattern`,
  `refs`, `bankId`.
- Existing generator, flow and job tests stay green and unedited except for the new `GenerationJob`/`start` signatures.

**Done when**: tests green and `processResources` succeeds; by hand (user): with a filled bank, choosing Senior shows
"Your assessment is ready" at once and the log has the "Built a senior assessment from the bank" line; `claude`
is not started; repeating the same level several times rotates the questions (log shows `served before` counts).

---

## Phase 2 (frontend, tiny; can run beside phase 3, needs only the phase 1 contract)

Owner: frontend-subagent, file `src/main/resources/static/js/components/AssessmentComponent.js` only (no new file,
no route, no `SpaController`/`SecurityConfig` change, no README).
- In the "ready" box (line ~73-75, `v-if="loading && ready"`) add one line under the existing paragraph, shown only when
  `genStatus && (genStatus.source === 'BANK' || genStatus.source === 'MIXED')`:
  `<p class="muted">Prepared from the question bank.</p>` (use an existing muted/secondary text class from
  `css/style.css`; add none). Set `liveMessage` unchanged ("Your assessment is ready").
- Nothing else: the `DONE` status from the POST already goes through `onGenerationStatus`; keep the loading text while
  `status` is `QUEUED`/`RUNNING` untouched. The typical-time hint ("usually about N minutes") reads `typicalSeconds` and
  stays correct because bank jobs do not record durations.
- Manual check (no JS runner): bank full: ready box with the line, no stage list flash; bank empty: unchanged;
  `processResources` ok.

---

## Phase 3 (backend): hybrid by group

Depends on phase 1 (merged and reviewed). Do not start before phase 1 is approved: it edits `GenerationJobs`,
`BankAssembler` and `QuestionSource` again.

1. `QuestionPlan.random(seniority, random, Set<String> reservedTopics)`: new overload; reserved topics are removed from
   the story/concept topic pool and from the code themes that may be picked (`CodeThemes.forLevel` filtered); throws
   `IllegalStateException` when fewer than the needed distinct topics remain. The old `random(seniority, random)`
   delegates with an empty set (`QuestionPlanTest` stays green); add `static boolean canPlan(Seniority,
   Set<String> reservedTopics, Set<Group> liveGroups)` that the builder uses to test feasibility without a model call.
   Coding patterns need no reservation (the live coding group is written whole, only used when the bank gives no coding
   questions).
2. `AssessmentGenerator`: package-private `GeneratedParts generateParts(Seniority, QuestionPlan, Set<Part> live,
   GenerationProgress)` where `Part` = `STORY, CODE, CONCEPT, CODING`: the existing `generate` body, but it starts only
   the requested writer calls, `MultipleChoiceSet.of` gets null for groups not requested (as `multipleChoiceBatch`
   already does), `improve` runs the checks, the blind review and the rewrite over the live questions only, and the
   `WRITING_CODING`/`TESTING_CODING` stages are skipped when coding is not live. Returns per-group lists of
   `MultipleChoiceQuestion` (options shuffled, real names removed) and the coding list. `generate(...)` becomes
   `generateParts` with all four parts then `interleave`, with identical behaviour and prompts (flow tests stay green
   unedited; **no prompt text changes**).
3. `QuestionSource`: replace `pickFull` by `Optional<BankPick> pick(Seniority, String username, Set<Part> groups,
   Predicate<Set<String>> liveRemainderPlannable)` or, simpler, keep `pickFull` and add `Optional<BankPick>
   pickGroups(level, username, Set<Part> wanted)`; `BankAssembler.select` takes the wanted groups and returns only
   those. `BankPick` then carries per-group lists instead of a finished `GeneratedAssessment` (the builder
   interleaves). Decisions 7 and 8 apply: groups are asked for in this order of subsets: all four; then by descending
   saved cost (coding, story, code, concept); the builder skips a subset when `QuestionPlan.canPlan` fails for the
   reserved topics; a subset whose seen count exceeds `max-seen` loses its most-seen group and is retried.
4. New package-private `assessment/AssessmentBuilder` (`@Service`; takes `AssessmentGenerator`, `QuestionSource`,
   `@Value use-bank`): `Built build(level, username, GenerationProgress)` used by `GenerationJobs.run` instead of calling
   the generator directly: picks, builds the plan with the reserved topics, `generateParts` for the live groups, merges
   with `interleave`, returns `Built(GeneratedAssessment, List<QuestionRef>, Source)` (`BANK` is only the instant
   path; here `MIXED` when both are present, `GENERATED` when none from the bank). `GenerationJob.succeed` takes the
   source and refs. `GenerationJobs.start` keeps its full-bank instant path (now `pickGroups` with all four).
   Log decision 12 hybrid line.
5. A group chosen from the bank is gone from the live work: the live parts still run in parallel as now; a hybrid job
   that needs only coding or only the concept group finishes in the time of those calls.

**Tests**: `QuestionPlanTest` (reserved topics never appear; impossible reservation throws; `canPlan`);
`AssessmentGeneratorFlowTest`-style (`generateParts` with only CONCEPT live makes exactly one writer call plus the
review and no coding call; with only CODING live makes one coding call and no review call; stages reported
accordingly; live questions never use a reserved topic); `BankAssemblerTest` (subsets: bank with only story and coding
material returns those groups; topics reserved by a chosen group are excluded from the others);
`AssessmentBuilderTest` (empty bank = one `generate`-equivalent call set, same as before; only coding in the bank = coding
from the bank and three MC calls; MC full but coding missing = no MC call; final order equals the live order; hidden
data never in the view; source `MIXED`; the bank throwing does not fail the job); `GenerationJobsTest` (status source
`MIXED`, stages for the live part only, `typicalSeconds` only for `GENERATED`).

**Done when**: tests green; by hand (user): empty a bank group by SQL (`update bank_coding_questions set retired = true`),
start a level and see only the coding stages in the log/progress.

---

## Order and parallelism

1. Phase 1 (backend), then manager review. 2. Phase 2 (frontend) and Phase 3 (backend) can run at the same time (they
share no file: static vs java/yaml; README is touched only by backend). 3. Manager review of both, then
ARCHITECTURE.md/PROGRESS.md updates.

## Assumptions (tell the user)

- The bank is shared by all users; "seen" is per signed-in user; a user's Start marks the questions as served, nothing
  earlier does.
- Questions a candidate was served are allowed again only when the bank cannot supply unseen ones, up to 3 per
  assessment (`assessment.bank.max-seen`), otherwise the assessment is (partly) generated live.
- Level `junior/mid/senior` rows only come from the bank job; nothing in the live path writes to the bank.
- Option order is re-shuffled every time a question is served; the question text is exactly what was stored.
- A bank-built assessment never calls Claude, so it works when Claude is down or the usage limit is reached.
- Retiring a question (`retired = true`, by SQL) removes it from serving immediately; there is no cache.

## Risks and checks by hand

- **Question quality is whatever the bank job saved** (checked, reviewed, not rewritten); a bad question can be retired by
  SQL. Serving makes a bad question visible to many candidates.
- **Hidden data in the session**: bank-built `CodingQuestion`s hold harness, reference and tests like live ones; the
  `AssessmentView` filter is the only guard, covered by the new security test.
- **Concurrency**: reads only until `markServed`; the unique key and the catch on `DataIntegrityViolationException`
  keep two requests of one user safe. `timesUsed` uses an atomic SQL increment (no read-modify-write). The instant path
  runs on the request thread: keep its queries light (projections, no TEXT).
- **Bank rows from before level/pattern normalisation**: coding rows must carry the short `pattern`; the assembler
  needs two different patterns, so a bank of one pattern per level never serves coding (live fallback).
- **Repeats** for heavy users of a thin bank are limited by `max-seen`; with a small bank most assessments will still be
  generated live. The Settings page shows the counts so the user can see why.
- **Transaction boundaries**: `pickFull` is read-only; `markServed` is one transaction and is never called inside the
  `GenerationJobs` monitor.
- DB: new table `bank_servings` is created by `ddl-auto: update`; the PostgreSQL user needs DDL rights (as for the bank
  tables). No existing column changes.

## ARCHITECTURE.md and README text (apply when the phases land; the Decisions entry below is already recorded as planned)

- Section 3: `assessment` row: `QuestionSource`, `QuestionRef`, `BankPick`, (phase 3) `AssessmentBuilder`; `bank` row:
  `BankServing`, `BankAssembler`, `BankQuestionSource`, `McRef`, `CodingRef`. Dependency direction: `bank` implements an
  interface of `assessment`; `assessment` never imports `bank`.
- Section 4.2: after step 2 add "If the bank can supply the whole assessment (all 10 multiple-choice and 2 coding
  questions, at most `assessment.bank.max-seen` of them served to this user before) `POST /api/assessment/generation`
  answers 202 with a `DONE` job of source `BANK` and no model call." Step 4 (`start`): "marks the bank questions as served
  for the user and counts their use."
- Section 5: `source` values `GENERATED | BANK | MIXED`. Section 6: table `bank_servings`. Section 8: bank rows are
  mapped to candidate questions with fresh option order; servings are recorded at Start. Section 9:
  `assessment.use-bank`, `assessment.bank.max-seen`. Section 10: live-generated questions do not enter the bank.
- README Configuration: "`assessment.use-bank` (default `true`) builds assessments from the question bank when it
  can; `assessment.bank.max-seen` limits repeated questions."
