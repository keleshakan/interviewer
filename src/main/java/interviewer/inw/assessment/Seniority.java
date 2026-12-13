package interviewer.inw.assessment;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

public enum Seniority {
    JUNIOR("junior", "Junior", "0-2 years of experience. Focus on fundamentals, basic data structures and simple algorithms.",
            10, 15,
            """
            - Story questions: fundamentals applied to a small, concrete situation at work: choosing the right
              collection, basic exception handling, simple SQL and HTTP requests.
              Story: 2-3 sentences per paragraph, optionally with a code snippet of up to 10 lines.
            - Code questions: a snippet of 5-10 lines (a short main method or one small method) testing one basic
              concept. Readable, no tricks beyond the planned theme.
            - Concept questions: short and direct, on fundamentals: String and collection behaviour, exceptions,
              HTTP methods and status codes, simple SQL.
            - Coding: two Easy LeetCode-style problems, each for about %d minutes: one loop, a hash map or a simple
              technique; constraints up to 10^4, so a clear O(n) or O(n log n) solution is enough.
            """),
    MID("mid", "Mid-Level", "2-5 years of experience. Focus on problem solving, clean code and REST APIs.",
            10, 15,
            """
            - Story questions: apply knowledge to a realistic production situation: finding the cause of a described
              bug, choosing between two designs, spotting a code smell, SQL query and index behaviour, basic thread
              safety. Story: 3-4 sentences per paragraph, often with a code snippet of up to 15 lines.
            - Code questions: a snippet of 10-20 lines with a few interacting parts (a small class, or two or three
              methods) that hides a common pitfall an inexperienced developer misses. The answer needs a careful
              read, not just recognising a keyword.
            - Concept questions: direct questions on common pitfalls and APIs: equals and hashCode, streams,
              generics, REST API design (status codes, idempotency, validation), transactions, indexes.
            - Coding: two Medium LeetCode-style problems, each for about %d minutes, that need the right data
              structure or a standard technique; constraints up to 10^5, so an O(n^2) solution is too slow.
            """),
    SENIOR("senior", "Senior", "5+ years of experience. Focus on complex algorithms, system design, concurrency and optimization.",
            10, 15,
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
            - Coding: two hard Medium LeetCode-style problems, each for about %d minutes, that need an efficient
              algorithm and careful edge-case handling; constraints up to 10^5 or more rule out a naive solution.
            """);

    /** The guidance bullet for the coding questions; every other bullet is about the multiple-choice questions. */
    private static final String CODING_BULLET = "- Coding:";

    private final String value;
    private final String label;
    private final String description;
    private final Duration multipleChoiceTime;
    private final Duration codingTime;
    private final String guidance;

    /**
     * @param multipleChoiceMinutes time for all multiple-choice questions together
     * @param codingMinutes         time for each coding question; also written into the guidance, so the LLM sizes
     *                              the problems for the time the candidate actually gets
     * @param guidance              difficulty instructions; its {@code %d} is replaced by {@code codingMinutes}
     */
    Seniority(String value, String label, String description, int multipleChoiceMinutes, int codingMinutes,
              String guidance) {
        this.value = value;
        this.label = label;
        this.description = description;
        this.multipleChoiceTime = Duration.ofMinutes(multipleChoiceMinutes);
        this.codingTime = Duration.ofMinutes(codingMinutes);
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

    /** Time limit for each coding question. */
    public Duration codingTime() {
        return codingTime;
    }

    /** Level-specific difficulty instructions for the LLM prompt. */
    public String guidance() {
        return guidance;
    }

    /** The guidance for the multiple-choice questions: every bullet except the coding one. */
    public String multipleChoiceGuidance() {
        return bullets().stream().filter(b -> !b.startsWith(CODING_BULLET)).collect(Collectors.joining());
    }

    /** The guidance for the coding questions: only the coding bullet. */
    public String codingGuidance() {
        return bullets().stream().filter(b -> b.startsWith(CODING_BULLET)).collect(Collectors.joining());
    }

    /** The guidance split into its bullets (a bullet starts with "- " and runs over its indented lines). */
    private List<String> bullets() {
        List<String> bullets = new ArrayList<>();
        for (String line : guidance.lines().toList()) {
            if (line.startsWith("- ") || bullets.isEmpty()) {
                bullets.add(line + "\n");
            } else {
                bullets.set(bullets.size() - 1, bullets.getLast() + line + "\n");
            }
        }
        return bullets;
    }
}
