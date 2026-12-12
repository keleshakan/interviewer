package interviewer.inw.assessment;

import java.time.Duration;
import java.util.Arrays;
import java.util.Optional;

public enum Seniority {
    JUNIOR("junior", "Junior", "0-2 years of experience. Focus on fundamentals, basic data structures and simple algorithms.",
            10, 15, 5,
            """
            - Story questions: fundamentals applied to a small, concrete situation at work: choosing the right
              collection, basic exception handling, simple SQL and HTTP requests.
              Story: 2-3 sentences per paragraph, optionally with a code snippet of up to 10 lines.
            - Code questions: a snippet of 5-10 lines (a short main method or one small method) testing one basic
              concept. Readable, no tricks beyond the planned theme.
            - Concept questions: short and direct, on fundamentals: String and collection behaviour, exceptions,
              HTTP methods and status codes, simple SQL.
            - Coding: a straightforward problem for about %d minutes, framed as a small task from a real project.
            - Classic: about fundamentals; a few clear sentences in the candidate's own words should be enough.
            """),
    MID("mid", "Mid-Level", "2-5 years of experience. Focus on problem solving, clean code and REST APIs.",
            10, 15, 5,
            """
            - Story questions: apply knowledge to a realistic production situation: finding the cause of a described
              bug, choosing between two designs, spotting a code smell, SQL query and index behaviour, basic thread
              safety. Story: 3-4 sentences per paragraph, often with a code snippet of up to 15 lines.
            - Code questions: a snippet of 10-20 lines with a few interacting parts (a small class, or two or three
              methods) that hides a common pitfall an inexperienced developer misses. The answer needs a careful
              read, not just recognising a keyword.
            - Concept questions: direct questions on common pitfalls and APIs: equals and hashCode, streams,
              generics, REST API design (status codes, idempotency, validation), transactions, indexes.
            - Coding: a problem for about %d minutes that needs a sensible data structure, framed as a real feature
              with business context.
            - Classic: a question where a good answer weighs two reasonable approaches or points of view.
            """),
    SENIOR("senior", "Senior", "5+ years of experience. Focus on complex algorithms, system design, concurrency and optimization.",
            10, 15, 5,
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
              paragraph describing a production system, its constraints and the observed symptoms, usually with a
              code snippet of 10-25 lines.
            - Code questions: a snippet of 15-30 lines of realistic production-style code (a small class with
              fields and several methods, threads or executors, or Spring and JPA annotations) where the obvious
              answer is wrong. Answering must require tracing several steps, thread interleavings or framework
              behaviour; the bug must not be visible from a single line. Wrong answers are what a mid-level
              developer would expect.
            - Concept questions: hard and direct, testing deep knowledge rather than trivia: the Java Memory Model
              and happens-before, garbage collection, isolation levels, proxy behaviour.
            - Coding: a demanding problem for about %d minutes that needs an efficient algorithm and careful edge-case
              handling, framed as a real production feature, with input size limits that rule out a naive solution.
            - Classic: a demanding question where a strong answer discusses trade-offs, failure modes and
              experience from real projects (for architecture: scale, consistency, cost and the team).
            """);

    private final String value;
    private final String label;
    private final String description;
    private final Duration multipleChoiceTime;
    private final Duration codingTime;
    private final Duration classicTime;
    private final String guidance;

    /**
     * @param multipleChoiceMinutes time for all multiple-choice questions together
     * @param codingMinutes         time for the coding question; also written into the guidance, so the LLM sizes
     *                              the problem for the time the candidate actually gets
     * @param classicMinutes        time for the classic question
     * @param guidance              difficulty instructions; its {@code %d} is replaced by {@code codingMinutes}
     */
    Seniority(String value, String label, String description, int multipleChoiceMinutes, int codingMinutes,
              int classicMinutes, String guidance) {
        this.value = value;
        this.label = label;
        this.description = description;
        this.multipleChoiceTime = Duration.ofMinutes(multipleChoiceMinutes);
        this.codingTime = Duration.ofMinutes(codingMinutes);
        this.classicTime = Duration.ofMinutes(classicMinutes);
        this.guidance = guidance.formatted(codingMinutes);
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

    /** Time limit for the coding question. */
    public Duration codingTime() {
        return codingTime;
    }

    /** Time limit for the classic question. */
    public Duration classicTime() {
        return classicTime;
    }

    /** Level-specific difficulty instructions for the LLM prompt. */
    public String guidance() {
        return guidance;
    }
}
