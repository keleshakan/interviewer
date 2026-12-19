# Plan: parallel assessment generation

Date: 2026-12-19. Scope: backend only (package `interviewer.inw.assessment`, `interviewer.inw.llm`, config, tests, docs).
No API, JSON, frontend or `GenerationStatus` change. The user approved the extra Claude usage.

Read first, in this order: `AssessmentGenerator.java`, `LlmClient.java`, `GenerationJob.java`, `GenerationJobs.java`,
`AssessmentGeneratorFlowTest.java`, `QuestionReviewerTest.FakeLlm`.

## 1. Decision

Today one generation is serial: MC call (10 questions, 16000 max tokens) -> checks -> review -> rewrite -> coding call
-> reference runs. Output length decides the wall time of a call, so the plan is:

1. Split the MC call into three calls (stories, code, concepts) that run in parallel.
2. Start the coding call (and its reference-solution/test building) at the same moment, in parallel with the MC path.
3. Everything after the three MC calls (checks, snippet runs, blind review, rewrite, `withoutRealNames`, `shuffleOptions`)
   stays exactly as it is, on the merged 10 questions, on the job thread.

Expected wall time: before = MC(16k) + review + rewrite + coding. After = max(longest MC group, coding) + review +
rewrite (coding is normally hidden behind the MC path). The output is the same `GeneratedAssessment`.

Why checks stay on the merged set: `improve()`, `MultipleChoiceChecks`, `SnippetVerifier`, `QuestionReviewer` (one blind
review that sees all 10), the `MAX_REWRITES = 4` cap and the `Slot` numbering all work on the whole set. Running them
per group would triple the review calls and change the rewrite cap. Rejected: per-group improve.
Rejected too: pipelining the snippet run into the code-group thread (saves about 6 s, complicates the verdict
bookkeeping); revisit after measuring.

## 2. Splitting plan, prompt and schema per group

Nothing new is needed in the prompt/plan/schema code; the builders already omit a group with 0 questions:

- Prompt: `multipleChoicePrompt(seniority, stories, code, concepts, planText, "")` with counts `(3,0,0)`, `(0,3,0)`,
  `(0,0,4)`. The wording is identical; the "Storytelling" block appears only in the story call.
- Plan text: `plan.describeMultipleChoice(indexes, List.of(), List.of())` etc. with all indexes of that group (0..n-1).
  So each call numbers its entries from 1 and only sees its own plan lines.
- Schema: `AssessmentSchema.multipleChoice(3,0,0)` / `(0,3,0)` / `(0,0,4)` (`minItems = maxItems = n`).
- Response type stays `LlmMultipleChoiceSet`; the two other fields are null.
- Schema name for logs: keep `"multiple_choice"` for the rewrite call (the tests and log lines use it); use
  `"multiple_choice_stories"`, `"multiple_choice_code"`, `"multiple_choice_concepts"` for the three first calls
  (distinct log lines per call). Tests then tell the calls apart by name instead of by schema shape.

Merge (job thread, after all three are done): build `new LlmMultipleChoiceSet(stories.storyQuestions(),
code.codeQuestions(), concepts.conceptQuestions())` in this fixed order, never in completion order, then
`MultipleChoiceSet.of(...)`. Size check per group inside each part (same message "The model returned an incomplete
assessment. Please try again."). `mixed()` gives C1,S1,K1,S2,C2,S3,K2,C3,K3,K4 as before.

Invariants (topics 10 distinct, kinds distinct per group, at most one "what is wrong" code question, distinct story
names/openings) come from `QuestionPlan.random`, not from the model, so they hold regardless of the split. There is no
cross-question duplicate check in code today; do not add one. Known cost of the split: a call no longer sees the
other groups' plan lines. The topics are distinct by plan, so the risk is small; check by eye in the first live runs.

## 3. Output limits per group

In `AssessmentGenerator` replace the single per-question constant for the first calls by per-group constants (keep
`TOKENS_PER_QUESTION`, `TOKENS_OVERHEAD`, `multipleChoiceTokens(int)` unchanged: the rewrite call still uses them, at
most 4 questions):

| Call | Questions | Per question | Overhead | maxTokens | After a cut-off retry (x2) |
|---|---|---|---|---|---|
| stories | 3 | 2000 | 1000 | 7000 | 14000 |
| code | 3 | 1800 | 1000 | 6400 | 12800 |
| concepts | 4 | 1000 | 1000 | 5000 | 10000 |
| coding (unchanged) | 2 | | | 10000 | 20000 |

Add `static int groupTokens(Group group, int questions)`. Each is far below 16000, stories are the largest, and every
retry stays under `LlmClient.MAX_RETRY_TOKENS` (32000). With the existing formula (`llm.read-timeout` 5 min + 1 min per
1000 tokens, cap 25 min) the per-call timeouts become 12 / 11.4 / 10 / 15 min instead of 21 min for the old MC call;
no change to the formula or to `application.yaml` timeouts. A timeout is still retried once inside `LlmClient`
(per call, in its own thread), and a cut-off is still retried once through `chatRetryingCutOff`. Worst case is now the
slowest part, not the sum.

## 4. Concurrency design

### 4.1 LlmClient: configurable slots

- Replace `Semaphore oneAtATime = new Semaphore(1, true)` by `new Semaphore(maxConcurrent, true)` (still fair = FIFO).
- New property `llm.max-concurrent`, default 4, read by the `@Autowired` constructor
  (`@Value("${llm.max-concurrent:4}") int maxConcurrent`); clamp with `Math.max(1, maxConcurrent)`.
- Test constructors (the 3-arg public one, the 5-arg and 7-arg package-private ones) keep 1 slot so existing tests
  stay valid; add an 8-arg package-private one that takes `maxConcurrent`.
- `application.yaml`: `max-concurrent: ${LLM_MAX_CONCURRENT:4}` with a comment (up to 4 `claude` processes at once:
  3 multiple-choice writers + 1 coding writer; `1` gives back the old one-at-a-time behaviour and the code still
  works, only slower).
- Everything else in `chatJson` is already per-call state (temp system file with a unique name, per-request
  `CommandRunner.Request`, `ProcessCommandRunner` creates its own stderr file and virtual reader threads, `workDir()`
  is synchronized). No change needed. Update the class Javadoc and the comment on the semaphore.
- Interrupt while waiting for a slot still ends in `LlmException("Interrupted while waiting for Claude.")` with the
  flag restored; unchanged.

Grading vs generation: no priority. Grading (one background thread, one call at a time) and generation share the
fair FIFO. A generation uses at most 4 slots; if grading holds one, the fourth part simply waits for the first free
slot. Submit the parts in this order so the shortest one waits: coding, stories, code, concepts. Rejected: a separate
slot pool or reserved slot for generation (raises the real concurrency to 5 for an almost invisible gain);
priority queue (more code for no measured problem).

`GenerationJobs` stays at one generation thread and a queue of 4 (two generations at once would mean 8 CLI processes
fighting for the account limits). Update its class Javadoc: the reason is no longer "the model answers one request
at a time" but the account's rate limits and the process count. `modelBusy` (grading backlog > 0) and the queue
position keep their meaning; the page text "Another request is being processed first" stays acceptable.

### 4.2 Thread pool and fail-fast helper

New package-private class `GenerationParts` in `interviewer.inw.assessment` (justified: the cancel/fail-fast logic is
about 60 lines and must be unit-tested without the generator). Used with try-with-resources:

```java
try (GenerationParts parts = new GenerationParts(pool)) { ... }
```

API (package-private):

- `<T> Part<T> start(String name, Callable<T> task)`: submits on the pool, logs `INFO "Part {} finished in {} s"`
  (or WARN with the message on failure), and puts the finished part on an internal `LinkedBlockingQueue`
  (override `FutureTask.done()`).
- `void awaitAll(Part<?>... wanted)`: blocks until all `wanted` are done. It watches ALL started parts: the first part
  that finishes with an exception (even one not in `wanted`) makes it throw that exception, unwrapped from
  `ExecutionException`: `RuntimeException` and `Error` as they are (so `LlmException` messages such as "The model's
  answer was cut off. Please try again." and `AssessmentGenerationException` reach `GenerationJobs` unchanged;
  `GenerationCancelledException` stays a cancel). The tasks throw no checked exceptions; a checked cause (should not
  happen) is wrapped in `IllegalStateException`.
- `void failIfAnyFailed()`: non-blocking; throws the first recorded failure (same unwrapping), else returns.
- `close()`: `cancel(true)` on every unfinished part (this interrupts the worker, `ProcessCommandRunner` kills the
  `claude` process and its children, the slot is released in `chatJson`'s `finally`). Does not wait for the workers.
- `Part.get()`: the value of a finished part (after `awaitAll`).
- If the waiting thread is interrupted (job cancelled: `GenerationJob.cancel` -> `future.cancel(true)`), `awaitAll`
  restores the interrupt flag and throws `GenerationCancelledException`.

Because the first failure wins and the others are cancelled only afterwards, an interrupt-induced "interrupted" error
of a sibling can never replace the real message.

Pool: in `AssessmentGenerator`, `Executors.newCachedThreadPool(Thread.ofPlatform().name("generation-part-", 0)
.daemon().factory())` (platform daemon threads like `GenerationJobs`; at most 4 are alive per generation because only
one generation runs at a time). `@PreDestroy void shutdown() { pool.shutdownNow(); }`. Keep the public constructor
`AssessmentGenerator(LlmClient, CodeRunner, boolean)` (tests use it, one with a null `LlmClient`); the pool is created
there and starts no thread until used. Add a package-private constructor taking an `ExecutorService` only if a test needs it.

### 4.3 New generate() flow (job thread unless stated)

```
try (GenerationParts parts = new GenerationParts(pool)) {
    progress.stage(WRITING_QUESTIONS);                 // before any call: a cancelled job spends no quota
    CodingPart coding = startCoding(parts, seniority, plan);   // worker: coding call -> validate -> build tests
    Part<LlmMultipleChoiceSet> stories  = parts.start("stories",  () -> writeGroup(STORY,   ...));
    Part<LlmMultipleChoiceSet> code     = parts.start("code",     () -> writeGroup(CODE,    ...));
    Part<LlmMultipleChoiceSet> concepts = parts.start("concepts", () -> writeGroup(CONCEPT, ...));
    parts.awaitAll(stories.part(), code.part(), concepts.part());   // a coding failure also ends this wait
    questions = MultipleChoiceSet.of(merge(...));
    GenerationProgress checked = stage -> { parts.failIfAnyFailed(); progress.stage(stage); };
    improve(seniority, plan, questions, checked);       // unchanged, still reports CHECKING/REVIEWING/REWRITING
    mc = shuffleOptions(withoutRealNames(questions.mixed()));
    checked.stage(WRITING_CODING);  coding.awaitWritten();      // returns at once when already written
    checked.stage(TESTING_CODING);  List<CodingQuestion> cq = coding.get();
    return new GeneratedAssessment(mc, cq);
}   // close(): cancels the coding part if the MC path failed, or any part if the job was cancelled
```

- `writeGroup` = `llmClient.chatRetryingCutOff(prompt..)` + the per-group size/null check. No `progress` inside workers.
- `CodingPart`: wraps a `Part<List<CodingQuestion>>` and a `CountDownLatch written`. The worker task does the coding call,
  `output.codingQuestions()` size/null check and `codingLengthProblems`, then counts the latch down (also in a
  `finally`, so a failure never leaves the job thread waiting), then `toCodingQuestion(...)` for both questions (the
  reference runs in `CodeRunner`). Split today's `writeCoding` into those two halves; remove its `progress` use.
  `awaitWritten()` = wait on the latch or on the part finishing; interrupt -> `GenerationCancelledException`;
  then `failIfAnyFailed()`.
- A coding failure is therefore noticed (a) during the wait for the three MC parts, immediately, and (b) at every stage
  boundary afterwards. A long review call in the middle is not interrupted (at most about a minute of delay); accepted.
- An MC-path failure (rule failure, `AssessmentGenerationException` from `improve`, cancel) leaves the try block, so
  `close()` interrupts the still-running coding worker: no orphaned `claude` process keeps using quota.

### 4.4 Stage reporting with overlapping work

Only the job thread calls `progress.stage(...)`. This keeps `GenerationJob` (single `current` stage, "earlier stages are
skipped"), `GenerationStatus`, `GenerationStage` and the page unchanged. Meaning of the stages after this change:

- `WRITING_QUESTIONS`: the parallel writing of everything (the three MC calls, with the coding call running beside
  them). The label stays "Writing the multiple-choice questions".
- `CHECKING_QUESTIONS`, `REVIEWING` (if enabled), `REWRITING` (if called): as now.
- `WRITING_CODING`, `TESTING_CODING`: reported at the end, in this order, always. Normally the coding part is already
  finished, so both flash by and end as "done"; when the coding part is slower than the MC path, the page shows
  "Writing the coding questions" / "Testing the coding questions" while the job really waits for it.
- Stage order reported is always `GenerationStage.values()` order, so `everyStageIsReportedInOrder` and
  `stagesThatDoNotRunAreNotReported` stay valid unchanged.

Rejected: a set of "current" stages in `GenerationJob` (changes `GenerationStatus` semantics and the skip logic for
no visible gain on a page that only shows one status line); reporting from worker threads (a cancel exception
thrown in a worker, and interleaved `current` changes).

### 4.5 Cancel, errors, timeouts

- Cancel (`GenerationJobs.cancel` -> `job.cancel` -> `future.cancel(true)` interrupts the job thread): the job thread is
  either in `awaitAll` / `awaitWritten` (-> `GenerationCancelledException`), in `improve` (the existing catches in
  `rewrite` and `QuestionReviewer.review` already call `GenerationCancelledException.throwIfInterrupted()`), or in the
  next `progress.stage` (throws because the job status is `CANCELLED`). In every case the try block exits and
  `close()` interrupts all parts. `GenerationJobs.run` catches `GenerationCancelledException` and calls `job.stopped`;
  unchanged.
- A worker interrupted by `close()` fails with `LlmException("The request to the model was interrupted.")` or
  `GenerationCancelledException`; nobody reads it any more (the part is already cancelled/ignored). Make sure the worker
  does not log it at WARN as a real failure: log at DEBUG when the part was cancelled by `close()`.
- One part fails (cut off twice, timed out twice, 429 exhausted, rule failure in size check, coding length problem):
  `awaitAll` / `failIfAnyFailed` throws its exception, the try block closes, the siblings are cancelled, and
  `GenerationJobs` marks the job `FAILED` with that exception's message (`LlmException` messages are user-safe).
  Messages unchanged: "The model's answer was cut off. Please try again.", "Claude took too long to answer (more
  than N minutes, tried twice). Please try again.", etc.
- Failures of review and rewrite stay best-effort (as now); the coding part is not best-effort (as now).
- Per-call timeout: unchanged formula `timeoutFor(prompt)`; each worker's call has its own limit and its own single
  timeout retry. The generation has no overall limit (as before).

## 5. Shared state and thread safety

Checked in the code:

- `AssessmentGenerator` fields are all final (`llmClient`, `codeRunner`, `reviewer`, `snippetVerifier`,
  `reviewEnabled`); `SnippetVerifier`, `QuestionReviewer` hold only the `CodeRunner` / `LlmClient`; static patterns are
  immutable. Safe.
- `RealNames`: stateless (the invented name comes from the hash of the real name, no map). Safe to call from the coding
  worker (title/description) while the job thread calls it for the MC questions. Do not add a cache.
- `QuestionPlan` and its records are immutable (`List.copyOf` / `toList`); sharing one plan between the job thread and
  workers is safe. Only read it; never mutate.
- `AssessmentSchema` static maps are shared and read-only; `JsonSchemas.sanitizeForClaude` copies, so concurrent
  `chatJson` calls are safe. Never put a schema map into a mutable structure that a worker changes.
- `ThreadLocalRandom.current()` (QuestionPlan, reviewer shuffle) must stay on the job thread; do not pass it to
  workers (the plan is made before any part starts).
- `MultipleChoiceSet` and the `LinkedHashMap`s in `improve` are mutable and used only on the job thread after the
  merge. Workers return their own result objects and share nothing else. The coding worker builds a new list.
- `CodeRunner`: its `Semaphore(MAX_CONCURRENT = 2)` is shared by the coding worker (reference runs, one JVM per input)
  and the job thread (snippet checks, 2 runs per snippet) and by background grading. It only makes them queue. The
  snippet checks may wait a few seconds behind the reference runs; no code change. Risk to watch: with 4 `claude`
  processes plus child JVMs running, the 4 s run timeout of `LocalSandbox` can fire on a slow machine, which would
  turn reference tests into "graded by AI review only". Check the WARN lines on the first live runs.
- Logging: SLF4J is thread-safe; the thread name is in the log pattern (`generation-N`, `generation-part-N`). Use the
  part name in the "finished in" line.
- `GenerationJob` is touched only by the job thread (stage) and request threads (status), already synchronized.

## 6. Backend tasks (backend-subagent)

Do them in this order; each ends with the listed tests green (`.\gradlew.bat test --tests "interviewer.inw.assessment.*"
--tests "interviewer.inw.llm.*"`).

1. `LlmClient` (+ `LlmClientTest`, `application.yaml`)
   - Semaphore with `maxConcurrent`, `@Value("${llm.max-concurrent:4}")`, clamp >= 1, 8-arg package-private constructor,
     existing constructors pass 1. Javadoc/comment update.
   - Tests: keep `runsOneRequestAtATimeInOrder` (1 slot). Add `allowsAsManyRequestsAtOnceAsConfigured` (3 slots, 4 calls:
     max running is 3, the fourth starts when one is released), `aCountBelowOneMeansOne`, and one that an interrupted waiter
     for a slot throws `LlmException` with the flag set (existing behaviour, with 2 slots).
   - `application.yaml`: `llm.max-concurrent: ${LLM_MAX_CONCURRENT:4}` + comment.
2. `GenerationParts` + `GenerationPartsTest` (plain threads and latches, no LLM):
   - all parts succeed, values returned; first failure thrown with the original exception instance; siblings
     blocked on a latch are interrupted (record `InterruptedException` in the task) after the failure and after
     `close()`; the interrupt of the waiting thread gives `GenerationCancelledException` with the flag kept and cancels
     the parts; `failIfAnyFailed` is non-blocking and throws only after a failure; `Error` is rethrown as is.
3. `AssessmentGenerator`
   - Constants `STORY_TOKENS_PER_QUESTION` 2000, `CODE_...` 1800, `CONCEPT_...` 1000, `groupTokens`.
   - Add `writeGroup`, split `writeCoding` into the call+validate half and the `toCodingQuestion` half, add `CodingPart`
     (latch), the pool, `@PreDestroy`, and the new `generate(seniority, plan, progress)` of section 4.3. Delete the old
     single MC call. Keep the public/package signatures used by tests.
   - Keep `improve`, `rewrite`, `withoutRealNames`, `shuffleOptions`, `mix`, `toCodingQuestion` and the prompts as they are
     (only the new schema names for the three first calls).
   - Update class Javadoc ("two calls" -> "three parallel multiple-choice calls beside the coding call").
4. `GenerationJobs` class Javadoc only (reason for one generation at a time).
5. Tests (section 7), then docs (section 8).

Done when: all tests in `interviewer.inw.assessment.*` and `interviewer.inw.llm.*` pass; the generated assessment has the
same mix and order as before; no frontend file and no `GenerationStatus` field changed. Do not start the server.

## 7. Tests to change or add

`QuestionReviewerTest.FakeLlm`: make `prompts` a `CopyOnWriteArrayList` (the fake is now called from several threads);
add `Collections`-free helpers if needed. Any other fake used from workers must be thread-safe (the `AssessmentGeneratorFlowTest`
fields `writeCalls`, `flagged`, `stories`... are read from workers: make `writeCalls` an `AtomicInteger` or drop it).

`AssessmentGeneratorFlowTest` (the fake `answer()`):
- Recognise calls by schema name: `multiple_choice_stories` -> `LlmMultipleChoiceSet(list(stories), null, null)`,
  `multiple_choice_code` -> `(null, list(code), null)`, `multiple_choice_concepts` -> `(null, null, list(concepts))`,
  `multiple_choice` (only the rewrite) as the old rewrite branch (drop the `writeCalls++ == 0` trick), `review`, `coding`.
- Order of the first four calls is not deterministic: where tests assert `containsExactly("multiple_choice", "review",
  "coding")`, assert the multiset of the first four (`containsExactlyInAnyOrder(stories, code, concepts, coding)`) and then
  the exact sequence of the rest (`review`, rewrite `multiple_choice`). Add a small helper
  `schemaNamesAfterWriting()` that drops the first four. The rewrite prompt is no longer `prompts.get(2)`: add
  `rewritePrompt()` = the prompt named `multiple_choice`; update `questionsTheReviewFlagsAreRewrittenInTheirPlace`,
  `atMostFourQuestionsAreRewritten`, `aCodeQuestionWithAWrongKeyIsRewrittenFirst...`, the `llm.prompts.get(1)` uses
  (`aQuestionThatBreaksARuleIsRewritten...`, `aFieldFarOverTheLengthLimit...`, `aKeyThatStaysWrong...`,
  `theSnippetCheckRunsWithoutTheReview`, `aQuestionWhoseWrongAnswers...`).
- `theMultipleChoiceAndCodingQuestionsAreWrittenInSeparateFocusedCalls`: now 4 first calls; each MC prompt contains only
  its own group (`storyQuestions: exactly 3` and no `codeQuestions:` / `conceptQuestions:` in the story call, etc.),
  the story call contains "Storytelling", the others do not, the coding prompt has no `storyQuestions`; the schema of each
  has exactly one group with `minItems` 3 / 3 / 4; `maxTokens` per call equals `groupTokens` and is below 16000 with
  stories the largest; the plan lines of each call hold only that group's topics (compare with `plan`). Final question
  order still `C1?, S1?, K1?, S2?, C2?, S3?, K2?, C3?, K3?, K4?`.
- `aCancelStopsTheGenerationAtTheNextStage` and `aCancelDuringTheRewriteOrReviewIsNotSwallowed`: the coding call is
  now part of the calls; assert with `contains` / `doesNotContain("multiple_choice")` for the rewrite instead of exact
  lists.
- New tests:
  1. `theFourFirstCallsOverlap`: the fake counts down a `CountDownLatch(4)` and awaits it (5 s timeout, otherwise throws
     `AssertionError`) in every first call; also record the maximum number of calls in flight (`AtomicInteger`) = 4. A
     serial implementation fails by timeout.
  2. `theOrderDoesNotDependOnWhichGroupFinishesFirst`: the story call sleeps longest, the concept call returns first
     (use latches, not sleeps where possible); the final order is the same as above.
  3. `aCancelWhileTheCallsRunInterruptsAllOfThem`: all four first calls block on a latch and record being interrupted;
     run `generate` in a separate thread, wait until all four started, interrupt that thread; expect
     `GenerationCancelledException`, and all four fakes saw the interrupt (await a second latch); no `review` call.
  4. `aJobCancelThroughTheProgressCallbackStopsEverything`: progress throws `GenerationCancelledException` at
     `CHECKING_QUESTIONS` while the coding part is still blocked: the coding call is interrupted.
  5. `aFailingGroupCancelsTheOthersAndKeepsItsMessage`: the concept call throws `LlmException("The model's answer was cut
     off. Please try again.")` while the other three block: that exception (same message) comes out, the other three are
     interrupted, no review call.
  6. `aFailingCodingCallEndsTheWaitForTheQuestions`: the coding call throws while the three MC calls block: its
     message comes out and the MC calls are interrupted.
  7. `aCodingFailureAfterTheQuestionsAreWrittenIsNoticedAtTheNextStage`: MC calls return at once, the coding call fails
     only when the review call starts (use `onReview` to release it and wait for the failure); expect the coding message
     and no rewrite call.
  8. `stagesAreReportedOnlyFromTheCallingThread`: record `Thread.currentThread()` in the progress callback; all the same
     thread; order still `GenerationStage.values()` with review and a flagged question.
  9. `aSlowCodingCallIsWaitedForAfterTheQuestions`: coding blocks until released from the `WRITING_CODING` progress
     callback (use a thread that releases it after the callback was seen); result contains the 2 coding questions.
- `AnswerTokenLimitsTest`: add `eachGroupCallIsSmallerThanTheOldSingleCallAndStoriesAreTheLargest`, `everyGroupCallFitsLongQuestions`
  (`groupTokens >= n * 1200`), `theRetryOfEveryGroupStaysWithinTheCap` (x2 <= `LlmClient.MAX_RETRY_TOKENS`). Keep
  the existing tests (rewrite formula unchanged).
- `AssessmentSchemaTest`: if missing, assert `multipleChoice(3,0,0)` has only `storyQuestions`, etc. (check first).
- `GenerationJobsTest`, `GenerationControllerTest`: expected to need no change; run them.
- `AssessmentGeneratorTest` (null `LlmClient`): expected unchanged.

## 8. Docs

`docs/ARCHITECTURE.md` (decision entry appended on 2026-12-19, see the end of that file). When the code lands, also change:
- 4.2 step 3: replace "Call 1 (... max 6000 tokens)" and "Call 2" by the three parallel calls + parallel coding call,
  the per-group token limits, and the stage meaning from section 4.4 above. (The text there still says 6000 tokens;
  the code says `1000 + 1500 x questions`; correct it.)
- 3 (packages): `GenerationParts`; `LlmClient` "up to `llm.max-concurrent` requests at once".
- 8, "LLM constraints": replace "One process at a time (fair `Semaphore(1)` ...)" with "up to `llm.max-concurrent` (default
  4) processes at once, fair FIFO; generation uses up to 4 (3 multiple-choice writers and the coding writer), grading 1,
  no priority".
- 9: add `llm.max-concurrent` row; fix the `llm.read-timeout` row (now 5 min + 1 min per 1000 tokens, cap 25 min).
- 10: replace "shares the single LLM slot with grading" with the new wording; add "4 parallel `claude` processes: more
  rate-limit (429) and memory pressure (each process roughly 200-300 MB), `LLM_MAX_CONCURRENT=1` restores serial calls".
- `README.md`, prerequisites list (after the "Claude Code installed and signed in" bullet): "Generating an assessment
  runs up to 4 `claude` calls at the same time to finish sooner; set `LLM_MAX_CONCURRENT` (`llm.max-concurrent`) to a
  lower number, or 1, if you hit rate limits or memory problems."

## 9. Frontend tasks

None. No endpoint, status field or text changes. `GenerationStatus.stages` and `currentStage` keep their shape.
`typicalSeconds` (mean of the last 5 successful runs, in memory) will drop by itself after a few generations.

## 10. Order

Strictly backend, one agent: LlmClient -> GenerationParts -> AssessmentGenerator -> tests -> docs. `GenerationParts` and the
`LlmClient` change are independent and can be done in either order, but the generator needs both.

## 11. Risks and hand checks

- Parallel `claude` processes with one sign-in: refresh of the OAuth token by several processes at once, 429s. The
  existing retry (3 attempts, 2 s then 4 s) may be short for 4 parallel calls. First live run: read the log for "temporary
  problem (HTTP 429)", "usage limit" and "not signed in". Fallback: `LLM_MAX_CONCURRENT=2` or `1`.
- Quota: same total tokens plus about 3 more system prompts and cold starts (about 2 s each, in parallel).
- Quality: each MC call sees only its group's plan lines (see section 2); compare a few assessments by eye.
- Memory/CPU on the dev machine: 4 CLI processes plus child JVMs; the `LocalSandbox` 4 s run timeout can fire under load
  (check "graded by AI review only" WARNs).
- A cancel or failure kills the parts by interrupt; verify by hand once that no `claude` process stays after Cancel
  (Task Manager).
- Cut-off and timeout messages were the reported problem: per-call limits are now 7000/6400/5000/10000 tokens, so
  they should be rarer; the retry rules are unchanged.
- Not verified: whether Anthropic stops counting a killed request (already an open point).
- Measure: log line "Prepared a ... assessment in N s" before and after, on the same level.
