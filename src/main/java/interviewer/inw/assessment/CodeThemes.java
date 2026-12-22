package interviewer.inw.assessment;

import java.util.List;
import java.util.Map;

/**
 * What each code question's snippet is about, per level. {@link QuestionPlan} gives every code question a different
 * theme, so the difficulty comes from a concrete, level-appropriate pitfall instead of whatever the model thinks of
 * first (which tends to be easy). Topics must be names from {@link AssessmentSchema#TOPICS}. A topic without a
 * theme (System Design, Security, Messaging & Distributed Systems, Build & DevOps, AI-Assisted Development) never gets a code question: its
 * snippets could not run in {@code CodeRunner}, so the answer key could not be proven.
 */
final class CodeThemes {

    record CodeTheme(String topic, String description) {
    }

    private static final Map<Seniority, List<CodeTheme>> THEMES = Map.of(
            Seniority.JUNIOR, List.of(
                    new CodeTheme("Java Language", "a String method called without using its result (immutability)"),
                    new CodeTheme("Java Language", "== versus equals on Strings, one of them created with new"),
                    new CodeTheme("Java Language", "integer division and casting, such as 7 / 2 and (double) 7 / 2"),
                    new CodeTheme("Java Language", "pre-increment versus post-increment inside an expression"),
                    new CodeTheme("Java Language", "a switch statement with a missing break (fall-through)"),
                    new CodeTheme("Java Language", "char arithmetic, such as 'a' + 1 printed as an int and as a char"),
                    new CodeTheme("Data Structures & Algorithms", "an off-by-one loop boundary (< versus <=) over an array"),
                    new CodeTheme("Exceptions", "the order in which try, catch and finally blocks print"),
                    new CodeTheme("Exceptions", "a NullPointerException from calling a method on a field that was never set"),
                    new CodeTheme("Collections", "ArrayList add, remove by index and size"),
                    new CodeTheme("Collections", "HashMap put with a key that already exists"),
                    new CodeTheme("Java Language", "an overridden method called through a superclass reference"),
                    new CodeTheme("Web & REST APIs", "a Spring @GetMapping with @PathVariable versus @RequestParam: which "
                            + "URL reaches the method and which value is bound"),
                    new CodeTheme("Testing", "a JUnit test whose expected value is wrong, so it fails on correct code"),
                    new CodeTheme("Databases & SQL", "a SQL query with WHERE and ORDER BY on a small table given as rows")),
            Seniority.MID, List.of(
                    new CodeTheme("Collections", "equals overridden without hashCode, with the objects put in a HashSet"),
                    new CodeTheme("Collections", "removing elements in a for-each loop (ConcurrentModificationException)"),
                    new CodeTheme("Collections", "Arrays.asList returns a fixed-size list, so add throws"),
                    new CodeTheme("Collections", "List<Integer>.remove(1) removes by index, not the value 1"),
                    new CodeTheme("Java Language", "Integer caching: == between two Integers holding 127 and holding 128"),
                    new CodeTheme("Java Language", "stream laziness: map or peek with a side effect and no terminal operation"),
                    new CodeTheme("Java Language", "Optional.orElse evaluating its argument even when a value is present"),
                    new CodeTheme("Java Language", "the order of static and instance initializers and constructors"),
                    new CodeTheme("Java Language", "overloading chosen at compile time versus overriding at runtime"),
                    new CodeTheme("Web & REST APIs", "a @RestController method that catches an error and returns status "
                            + "200 with an error message in the body instead of a 4xx or 5xx status"),
                    new CodeTheme("Exceptions", "try-with-resources closing order and a suppressed exception"),
                    new CodeTheme("Concurrency", "count++ on a shared field from two threads without synchronization"),
                    new CodeTheme("Spring & Hibernate", "@Transactional on a method called from the same class"),
                    new CodeTheme("Databases & SQL", "WHERE versus HAVING in a query with GROUP BY and COUNT"),
                    new CodeTheme("Testing", "a Mockito stub whose argument never matches, so the mock returns null"),
                    new CodeTheme("Data Structures & Algorithms", "a recursive method with a wrong base case"),
                    new CodeTheme("JVM & Performance", "String concatenation in a loop versus StringBuilder")),
            Seniority.SENIOR, List.of(
                    new CodeTheme("Concurrency", "a non-volatile boolean flag read in a loop by another thread (visibility)"),
                    new CodeTheme("Concurrency", "a check-then-act race on a ConcurrentHashMap (get, then put)"),
                    new CodeTheme("Concurrency", "a CompletableFuture chain where an exception is lost or a callback "
                            + "runs on an unexpected thread"),
                    new CodeTheme("Concurrency", "two locks taken in opposite orders by two threads (deadlock)"),
                    new CodeTheme("Concurrency", "a parallel stream adding to a shared ArrayList"),
                    new CodeTheme("Concurrency", "a ThreadLocal in a thread pool that keeps a value from a previous task"),
                    new CodeTheme("Java Language", "double-checked locking for a lazy singleton without volatile"),
                    new CodeTheme("Java Language", "type erasure: an unchecked cast or generic array causing heap pollution"),
                    new CodeTheme("Collections", "a mutable HashMap key whose hashCode changes after it was inserted"),
                    new CodeTheme("Collections", "a subList or iterator used after the backing list was structurally modified"),
                    new CodeTheme("Exceptions", "a finally block that returns or throws and hides the original exception"),
                    new CodeTheme("JVM & Performance", "a memory leak through a static cache or listener list never cleared"),
                    new CodeTheme("JVM & Performance", "autoboxing with a Long accumulator in a hot loop"),
                    new CodeTheme("Spring & Hibernate", "@Transactional self-invocation: one bean method calling another "
                            + "@Transactional method of the same bean"),
                    new CodeTheme("Spring & Hibernate", "a lazy collection used after the transaction closed "
                            + "(LazyInitializationException)"),
                    new CodeTheme("Spring & Hibernate", "an N+1 query problem when iterating entities with a lazy association"),
                    new CodeTheme("Spring & Hibernate", "equals and hashCode of a JPA entity based on a generated id"),
                    new CodeTheme("Databases & SQL", "a lost update when two transactions read, modify and write the same "
                            + "row under READ COMMITTED"),
                    new CodeTheme("Web & REST APIs", "a POST endpoint that creates an order and is retried by the client "
                            + "after a timeout, creating a duplicate because there is no idempotency key"),
                    new CodeTheme("Java Language", "an overridable method called from a constructor, so the "
                            + "subclass sees an uninitialized field"),
                    new CodeTheme("Data Structures & Algorithms", "integer overflow in a binary search midpoint or a sum"),
                    new CodeTheme("Testing", "a test that passes by accident because an exception is swallowed or an "
                            + "assertion is never reached")));

    private CodeThemes() {
    }

    static List<CodeTheme> forLevel(Seniority seniority) {
        return THEMES.get(seniority);
    }
}
