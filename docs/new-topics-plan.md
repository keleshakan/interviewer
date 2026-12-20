# New topics: Security, Messaging & Distributed Systems, Build & DevOps (plan, 2026-12-20)

Author: manager. Request (user, translated): add Security, Messaging & Distributed Systems and Build & DevOps for now;
for these topics only multiple-choice questions, no coding questions.

Rules for everybody: nobody starts the app or a server; only backend-subagent runs
`./gradlew.bat test --tests "interviewer.inw.*" processResources -q`; no task makes a real model call.
Working tree has many uncommitted changes from earlier work: do not revert them.

## 1. Decision

- Append the three names to `AssessmentSchema.TOPICS` (11 -> 14). Exact names: `Security`,
  `Messaging & Distributed Systems`, `Build & DevOps`.
- "No coding" is read as: no coding (LeetCode) questions AND no code-snippet questions. They appear only in the
  **story** and **concept** groups (3 + 4 questions of the 3/3/4 mix). Reason: snippets about Spring Security, Kafka or
  Docker cannot run in `CodeRunner`, so `SnippetVerifier` would only SKIP them (it skips when `SnippetProgram.build`
  finds no runnable program), which leaves the answer key unproven; the user also said "no coding".
- Per-topic prompt guidance: one short text per new topic (what it covers, how it grows with level), added to the plan
  text only for story and concept lines. Today no topic has a description anywhere (the plan only prints
  `Topic: <name>`), so this is new but small, and is limited to the three new topics (the old ones are well known to
  the model and unchanged).
- Nothing else changes: no migration, no frontend change, no bank change.
- Rejected: a topic-balancing tweak in the bank (see 4); per-level guidance maps (the plan record does not hold the
  level; one text with junior/mid/senior hints is enough, and `Seniority` guidance is already in the prompt);
  adding snippet themes for the new topics (cannot be verified); marking topics with a "kinds allowed" flag (more
  structure than needed).

## 2. How the exclusion works today (verified in the code)

- Coding questions have no topic at all (`QuestionPlan.CodingPlan(difficulty, pattern)`); they are chosen from
  `CodingPatterns`. So a new topic can never reach a coding question. Nothing to change; the bank's coding stats are
  by pattern, so nothing counts a topic as missing for coding.
- Code group: `QuestionPlan.random` picks code questions only from `CodeThemes.forLevel(level)`, one distinct topic per
  theme. A topic without a theme is never chosen for the code group ("System Design" is already such a topic). So
  **adding no `CodeTheme` for the new topics is the whole enforcement.** The test below pins it.
- Story and concept groups take the remaining topics from `AssessmentSchema.TOPICS` minus the code topics minus
  `reservedTopics`, so the new topics can appear there at once.
- `QuestionPlan.canPlan`: free topics = TOPICS minus reserved. The code group still needs 3 free **themed** topics
  (unchanged: themed topics are the old ones only); story + concept need free topics for 3 + 4. The 3 new topics only
  add free topics, so every plan that was feasible stays feasible, and some hybrids that were not (for example 3
  reserved topics with all three groups live: 11 free >= 10) now are. No code change in `canPlan`.
- `BankAssembler` (serving) needs 10 distinct topics across the stored questions it picks, and the code group first;
  it takes whatever topics the bank has. With no stored questions for the new topics it behaves exactly as today.
  Later, stored story/concept questions of the new topics are usable like any other. No change.
- Existing data: `topic` is a plain `String` column on `bank_mc_questions` and `question_attempts` (not an enum, not
  in `EnumCheckConstraints`). Learn from Mistakes groups `QuestionAttempt`s by the string, so a new topic just becomes
  another row; unknown/old topics (e.g. "OOP & Design Patterns") already work the same way. No migration.
  `AssessmentSchema.canonicalTopic` maps case variants to the list; the three new names are included automatically
  because it reads `TOPICS`. The JSON schemas use `oneOf(TOPICS)`, so the model may answer with the new names.

## 3. Prompt guidance (backend)

New package-private class `interviewer.inw.assessment.TopicGuides` (pure, static):

    static Optional<String> of(String topic)

Texts (exact wording may be polished, keep each to 1 to 2 sentences and under 300 characters; no code in them):

- `Security`: "Security: authentication and authorization, password hashing, JWT and sessions, OWASP Top 10 (injection,
  XSS, CSRF), HTTPS/TLS basics, secrets handling and Spring Security concepts. Junior: the basics of each threat;
  mid: how Spring Security and tokens behave; senior: trade-offs, threat modelling, token lifecycle."
- `Messaging & Distributed Systems`: "Messaging and distributed systems: Kafka and RabbitMQ semantics (partitions,
  consumer groups, acknowledgements), delivery guarantees, idempotency, ordering, retries and timeouts, eventual
  consistency, CAP, the outbox pattern. Junior: queue versus topic and why retries duplicate; mid: idempotent
  consumers and ordering; senior: consistency trade-offs and failure modes."
- `Build & DevOps`: "Build and DevOps: Maven and Gradle (scopes, dependency conflicts, build lifecycle), Docker images
  and layers, CI/CD pipelines, configuration and the twelve-factor app, health checks, logs/metrics/tracing. Junior:
  what each tool does; mid: dependency and image behaviour; senior: pipeline and rollout trade-offs."

Use in `QuestionPlan.describeMultipleChoice(stories, code, concepts)`: for story and concept lines only, after
`"Topic: X."` append `" Cover: " + guide` when `TopicGuides.of(topic)` is present. Code lines unchanged. These lines
reach the prompt of both live generation and bank batches (both call `describeMultipleChoice`), so one place covers
both. Questions must be answerable without code: add one sentence to the guide text of each new topic is not
needed; the story and concept kinds already have no snippet.

Check `QuestionPlanTest` assertions that compare `describe()` text (`doesNotContain("Topic: Exceptions")` etc.); they
stay valid because the guide is appended after `"Topic: X."`.

## 4. Bank generation and starvation (no code change; assumption to confirm)

- `BankPlanner` balances by **cell** (level x kind: story/code/concept/coding against 3/3/4/2), not by topic. Each
  batch asks `QuestionPlan.random` for a plan, so topics are random within a batch: each story or concept slot picks
  from the free topics. With 14 topics, a new topic gets roughly 1/14 of the story and concept slots each (about
  3/14 of the 7 non-code questions per round), the same as an old non-code topic. It gets none of the code or coding
  slots (by design).
- Consequence: the bank already holds many questions for the 11 old topics, so the new ones start behind and catch up
  slowly (same rate as any topic, not faster). Serving does not need them (the assembler works with any topics), so
  nothing is blocked; new topics show up in assessments as soon as stored story/concept questions exist, and the
  hybrid path writes the rest live. Within live generation, new topics already get their normal chance (the plan is
  random over all 14).
- Optional later improvement, NOT in this task: weight `QuestionPlan` topic choice by the fewest stored questions per
  topic (needs the counts passed in; touches `BankGenerationService` and `QuestionPlan`). Product owner decides if
  the new topics should be filled faster.
- Settings -> Generation stats: `GET /api/bank/stats` returns topics found in the data; `GenerationSettings.js` just
  lists `lv.topics`. New topics appear automatically once a question is stored. No frontend change.

## 5. Tasks

### Phase 1 (backend-subagent; owns `src/main/java/**` and `src/test/**`)

Files:
1. `src/main/java/interviewer/inw/assessment/AssessmentSchema.java`: append the three names to `TOPICS` (keep the
   existing order; update the Javadoc if it names a count). Do not touch the schemas.
2. `src/main/java/interviewer/inw/assessment/TopicGuides.java` (new, final, package-private, private constructor):
   `of(String topic)` per section 3, backed by a `Map.of` with the three names written as the same literals as
   `TOPICS` (use constants shared with nothing else, but the test below asserts the keys are in `TOPICS`).
3. `src/main/java/interviewer/inw/assessment/QuestionPlan.java`: in `describeMultipleChoice(...)` append the guide for
   story and concept lines (section 3). No change to `random` or `canPlan`.
4. `src/main/java/interviewer/inw/assessment/CodeThemes.java`: no new themes. Add one sentence to the class Javadoc:
   topics without a theme (System Design, Security, Messaging & Distributed Systems, Build & DevOps) never get a code
   question.

Tests (update and add; the existing suite uses seeds, so also run all of `interviewer.inw.*`):
- `QuestionPlanTest.canPlanCountsTopicsAndCodeThemes`: with 14 topics, three reserved topics leave eleven, so all
  three groups now fit (`isTrue`). Replace the "all three groups do not fit" assertion by one that still fails:
  reserve five topics (nine left, ten needed) with all groups live -> `isFalse`; code + concept (seven) with five
  reserved -> `isTrue`. Update the comments. Keep the junior themed assertions (they still hold: only old topics are
  themed).
- `QuestionPlanTest.anImpossibleReservation...`: keep (nine left, ten needed); fix the comment ("Nine topics").
- New `newTopicsAreNeverInTheCodeGroupButCanBeInStoriesAndConcepts`: for each level and seeds 0..300 collect topics;
  assert code-question topics never contain any of the three new names; assert the union of story topics and the
  union of concept topics each contain all three new names.
- New `newTopicsHaveNoCodeTheme`: for each level, `CodeThemes.forLevel(level)` topics contain none of the three.
- New `codingPlansNeverCarryATopic` is not needed (the record has no topic); instead assert in the test above that
  `codingQuestions()` still has 2 entries for every seed.
- New `planWithReservedTopicsStaysFeasible`: reserve the 9 old non-code-needed topics so that only 5 free topics are
  left (all three new and two old): `canPlan(level, reserved, Set.of(STORY))` is true (3 needed) and
  `random(..., Set.of(STORY))` yields stories only from free topics; `canPlan(..., Set.of(CODE))` is false when the
  free themed topics are fewer than 3 (only the old themed ones count).
- New `TopicGuidesTest` (or inside `QuestionPlanTest`): `TopicGuides.of` is present for the three names, absent for
  "Java Language", and every key is in `AssessmentSchema.TOPICS`; `describeMultipleChoice()` of a plan that has a new
  topic in a story or concept contains " Cover: " for that line, and a code line never contains " Cover: ".
- Hard-coded counts: `BankAssemblerTest` uses its own `T0..T10` list (independent of `TOPICS`): leave it.
  `AssessmentBuilderTest` uses `TOPICS.get(firstTopic + i)` and `subList(0, 7)`: still valid. Search the test tree for
  `"System Design"`, `hasSize(11)`, `TOPICS.size()` and a "10 of N" count and fix any that break (none found by a
  grep of the current tree besides the ones above).
- `AssessmentSchema` schema tests (if any assert the enum list from `TOPICS`): they read `TOPICS`, so they follow.

Done when: `./gradlew.bat test --tests "interviewer.inw.*" processResources -q` is green (the known
`HkApplicationTests` failure is outside `interviewer.inw.*` and not part of this).

### Phase 2 (frontend-subagent): none

`js/components` has no hard-coded topic list (`GenerationSettings.js`, `LearningComponent.js`, `DashboardComponent.js`
and `AssessmentComponent.js` display the topic string from the API). `SpaController`, `SecurityConfig` and
`index.html` are untouched (no new page).

### Phase 3 (manager, after review): docs

- `docs/ARCHITECTURE.md`: in the `assessment` row ("fixed `TOPICS`") say 14 topics and mention `TopicGuides`; add the
  topic list once (Java Language, Collections, Data Structures & Algorithms, Web & REST APIs, Exceptions, Concurrency,
  JVM & Performance, Testing, Databases & SQL, Spring & Hibernate, System Design, Security, Messaging & Distributed
  Systems, Build & DevOps) and a sentence "Topics with no code theme (System Design and the three newest) appear only
  in story and concept questions". Fix text that says "ten different topics" only if it implies a total of ten
  topics (it means ten questions, keep). Append to the Decisions log:

  **2026-12-20: Three new topics (Security, Messaging & Distributed Systems, Build & DevOps), multiple choice without code.**
  - Decision: appended to `AssessmentSchema.TOPICS` (14 topics). They have no `CodeTheme`, so the plan never gives them
    a code-snippet question; coding questions have no topic. They appear in story and concept questions, with a short
    guide text per topic (`TopicGuides`) added to the plan lines of those questions.
  - Reason: the user asked for multiple choice only; snippets about Spring Security, Kafka or Docker cannot run in
    `CodeRunner`, so `SnippetVerifier` could only skip them. The exclusion needs no new mechanism because the code
    group already draws only from themed topics. `topic` is a plain string everywhere, so no migration.
  - Alternatives rejected: allowing snippet questions that are skipped by the verifier (unproven answer keys);
    per-level guides (the plan does not hold the level); topic-weighted bank generation (the new topics catch up at the
    normal rate; can be added if the product owner wants them filled faster).
  - Limits: the bank starts without these topics, so early assessments mostly show them through live generation or
    not at all; the guide texts are written once, not tuned against real output.
- `README.md`: add the three topics to the topic list line if it has one (grep showed only "results grouped by
  topic"; if no list exists, add one sentence under the question bank / assessment description).

## 6. Order and ownership

Phase 1 (backend-subagent) then Phase 3 (manager). No frontend work. No two agents touch the same file.

## 7. Risks and checks

- Seeded tests: adding topics changes shuffled output for a given seed. Any test that pins an exact plan for a seed
  (not found, tests compare plan to plan) would need an update; the full `interviewer.inw.*` run shows it.
- Model quality: the new topics are written from the guide text alone; check by hand a few generated story/concept
  questions per new topic (no code expected, no "what does this print" kinds; concept kinds are already code-free).
- Review step (`QuestionReviewer`) is blind and topic-agnostic; no change.
- Assumptions to confirm with the product owner: (a) "no coding" also excludes code-snippet questions;
  (b) the new topics need not be filled faster than others in the bank; (c) wording of the guide texts.
