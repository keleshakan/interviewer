package interviewer.inw.assessment;

import java.time.Duration;
import java.util.Arrays;
import java.util.Optional;

public enum Seniority {
    JUNIOR("junior", "Junior", "0-2 years of experience. Focus on fundamentals, basic data structures and simple algorithms.",
            20, 15, 15,
            """
            - Story questions: fundamentals applied to a small, concrete situation at work: choosing the right
              collection, basic exception handling, simple SQL and HTTP requests.
              Story: 2-3 sentences per paragraph, optionally with a code snippet of up to 10 lines.
            - Code questions: a snippet of 5-10 lines (a short main method or one small method) testing one basic
              concept. Readable, no tricks beyond the planned theme.
            - Concept questions: short and direct, on fundamentals: String and collection behaviour, exceptions,
              HTTP methods and status codes, simple SQL.
            """,
            """
            One small class or a short service method of 40-60 lines, for about %d minutes of reading. Plant 3
            issues a junior developer can find by reading carefully, in the way an assistant's first draft goes
            wrong: a plain bug or edge case (off-by-one, a null or empty input not handled, == on Strings, a
            resource not closed, an exception swallowed), a misleading name or copy-pasted logic, and one simple
            security or validation gap (SQL or a path built from user input, no input check). Each issue sits in
            one method or line. Each promptGap is one concrete thing the developer could have asked for ("say the
            input can be null or empty", "ask for parameterized queries"), not a restatement of the bug.
            """,
            """
            A small feature in one application, for about %d minutes: for example a REST endpoint with its data
            model, validation and error handling, or a simple CRUD module. Ask for the classes or layers, the data
            model, the endpoints and how errors are handled. No distributed systems.
            """),
    MID("mid", "Mid-Level", "2-5 years of experience. Focus on problem solving, clean code and REST APIs.",
            20, 20, 20,
            """
            - Story questions: apply knowledge to a realistic production situation, such as SQL query and index
              behaviour, REST API design, a code smell or basic thread safety. Story: 3-4 sentences per paragraph,
              often with a code snippet of up to 15 lines.
            - Code questions: a snippet of 10-20 lines with a few interacting parts (a small class, or two or three
              methods) that hides a common pitfall an inexperienced developer misses. The answer needs a careful
              read, not just recognising a keyword.
            - Concept questions: direct questions on common pitfalls and APIs: equals and hashCode, streams,
              generics, REST API design (status codes, idempotency, validation), transactions, indexes.
            """,
            """
            A Spring service with its controller or repository, 60-90 lines, for about %d minutes of reading.
            Plant 4 issues of the kind an assistant writes when the request does not state the constraints: a logic
            or edge-case bug (off-by-one, an empty result, integer overflow, a time zone or encoding assumption,
            a wrong equals or hashCode), a persistence pitfall (N+1 queries, @Transactional that does not apply
            because of self-invocation, lazy loading outside a transaction), a security problem (SQL, HTTP or
            string building from input, missing authorization, a secret in the code) and an API or design problem
            (a real library call used with the wrong unit, order or assumption, a catch that is too broad or
            swallows the exception, a name that says something the code does not do). At least one issue needs
            two or three lines of the class together to see. Each promptGap names a requirement a better request
            would have stated (a constraint, an input range, a security rule, who calls it concurrently), never
            the bug itself.
            """,
            """
            A service of a medium-sized system, for about %d minutes: for example an order or booking service that
            talks to a payment provider. Ask for the components, the data model, the API, how failures and retries
            are handled and where caching or a queue would help. One database, possibly a message broker.
            """),
    SENIOR("senior", "Senior", "5+ years of experience. Focus on complex algorithms, system design, concurrency and optimization.",
            20, 20, 25,
            """
            - Multiple choice: hard questions that challenge a developer with 5+ years of experience. Use topics such as
              subtle concurrency bugs (visibility, race conditions, deadlocks, CompletableFuture and thread pool pitfalls),
              JVM memory and garbage collection, performance under load, transaction isolation and locking,
              Spring and Hibernate pitfalls (N+1 queries, lazy loading, @Transactional proxies), caching, idempotency,
              retries and consistency in distributed systems, REST API idempotency and error handling, API and
              architecture decisions.
              All four answers must look plausible to a mid-level developer; wrong answers should be common misconceptions.
              Difficulty check for every question: if a developer with 3 years of experience would answer it at
              once without hesitation, it is too easy; make it harder.
            - Story questions: every question must require reasoning about its story. Story: 3-5 sentences per
              paragraph describing a production system, its constraints and the details the question needs, often
              with a code snippet of 10-25 lines.
            - Code questions: a snippet of 15-30 lines of realistic production-style code (a small class with
              fields and several methods, threads or executors, or Spring and JPA annotations) where the obvious
              answer is wrong. Answering must require tracing several steps, thread interleavings or framework
              behaviour; the answer must not be visible from a single line. Wrong answers are what a mid-level
              developer would expect.
            - Concept questions: hard and direct, testing deep knowledge rather than trivia: the Java Memory Model
              and happens-before, garbage collection, isolation levels, proxy behaviour.
            """,
            """
            Production-style code of 80-120 lines (a service with a scheduler, a cache, executors or a message
            listener), for about %d minutes of reading. Plant 5 issues that survive a quick read of fluent, idiomatic
            code, most of them not visible from a single line: a wrong concurrency assumption (a check-then-act
            race, a non-thread-safe object such as SimpleDateFormat shared between threads, a visibility problem),
            a resource or memory leak under load (an unbounded cache or queue, an unclosed stream or executor),
            a transaction or consistency problem (a remote call inside a transaction, no idempotency on retries,
            partial failure of a batch), a security problem (injection, a missing authorization check, a log line
            with sensitive data) and an API or edge-case problem (a library method with a different contract than
            it appears, overflow, time zone or encoding). Make at least two issues interact, so that fixing one
            naively exposes or hides the other. Each promptGap is a requirement a stronger request would have
            stated (expected load, concurrency, failure and retry behaviour, security rules), never a restatement
            of the bug. Do not rely on a method that does not exist or a signature that would not compile.
            """,
            """
            A distributed system or a large part of one, for about %d minutes: for example a system taking a million
            orders a day, a notification platform or a multi-tenant SaaS backend. Ask for the services and their
            boundaries, the data model and storage choices, consistency and failure handling, scaling and the main
            trade-offs, with numbers where they matter.
            """);

    private final String value;
    private final String label;
    private final String description;
    private final Duration multipleChoiceTime;
    private final Duration codeReviewTime;
    private final Duration designTime;
    private final String multipleChoiceGuidance;
    private final String codeReviewGuidance;
    private final String designGuidance;

    /**
     * The minutes are also written into the code review and design guidance (their {@code %d}), so the LLM sizes
     * those questions for the time the candidate actually gets.
     *
     * @param multipleChoiceMinutes time for all multiple-choice questions together
     * @param codeReviewMinutes     time for the code review question
     * @param designMinutes         time for the architecture design question
     */
    Seniority(String value, String label, String description, int multipleChoiceMinutes, int codeReviewMinutes,
              int designMinutes, String multipleChoiceGuidance, String codeReviewGuidance, String designGuidance) {
        this.value = value;
        this.label = label;
        this.description = description;
        this.multipleChoiceTime = Duration.ofMinutes(multipleChoiceMinutes);
        this.codeReviewTime = Duration.ofMinutes(codeReviewMinutes);
        this.designTime = Duration.ofMinutes(designMinutes);
        this.multipleChoiceGuidance = multipleChoiceGuidance;
        this.codeReviewGuidance = codeReviewGuidance.formatted(codeReviewMinutes);
        this.designGuidance = designGuidance.formatted(designMinutes);
    }

    public static Optional<Seniority> fromValue(String value) {
        return Arrays.stream(values()).filter(s -> s.value.equalsIgnoreCase(value)).findFirst();
    }

    public String value() {
        return value;
    }

    public String label() {
        return label;
    }

    public String description() {
        return description;
    }

    /** Time limit for all multiple-choice questions together. */
    public Duration multipleChoiceTime() {
        return multipleChoiceTime;
    }

    /** Time limit for the code review question. */
    public Duration codeReviewTime() {
        return codeReviewTime;
    }

    /** Time limit for the architecture design question. */
    public Duration designTime() {
        return designTime;
    }

    /** Level-specific difficulty instructions for the multiple-choice prompt. */
    public String multipleChoiceGuidance() {
        return multipleChoiceGuidance;
    }

    /** How many issues are planted in the code review question; the guidance names the same number. */
    public int codeReviewIssues() {
        return switch (this) {
            case JUNIOR -> 3;
            case MID -> 4;
            case SENIOR -> 5;
        };
    }

    /** How long the review code is and which issues to plant in it. */
    public String codeReviewGuidance() {
        return codeReviewGuidance;
    }

    /** How big the system to design is and what the answer should cover. */
    public String designGuidance() {
        return designGuidance;
    }
}
