package interviewer.inw.assessment;

import java.util.List;

/**
 * The kinds of classic (open-ended, unscored) question. {@link QuestionPlan} picks one at random for every
 * assessment, with a random subject, so the last question is not always the same kind of story.
 */
public enum ClassicKind {

    SCENARIO("Scenario", "a story about a decision or problem at work (see Storytelling), then an open question "
            + "about what you would do and why", List.of()),

    ARCHITECTURE("Architecture", "a direct architecture or system design question, without a story", List.of(
            "splitting a monolith into services", "a caching strategy for a read-heavy API", "designing a rate limiter",
            "events versus direct calls between services", "choosing between a relational and a document database",
            "handling failures between services (timeouts, retries, circuit breakers)", "designing for high availability",
            "versioning a public API", "processing long-running jobs in the background",
            "keeping data consistent across services")),

    JAVA("Java", "a direct question about Java or its ecosystem that the candidate explains in their own words, "
            + "without a story", List.of(
            "checked versus unchecked exceptions", "virtual threads", "immutability and records",
            "garbage collection and memory leaks", "Optional and null handling", "streams versus loops",
            "records, sealed classes and pattern matching", "dependency injection in Spring", "the equals and hashCode contract",
            "generics and type erasure", "thread safety of shared objects")),

    OPINION("Opinion", "a question asking for the candidate's own reasoned opinion on a topic in the software "
            + "industry, without a story; there is no single right answer", List.of(
            "AI coding assistants in everyday development", "whether AI will change what junior developers do",
            "remote versus office work for developer teams", "when microservices are worth it",
            "the value and cost of code reviews", "test-driven development", "when to pay back technical debt",
            "using open source in company products", "low-code platforms", "mastering one language versus learning many"));

    private final String label;
    private final String instruction;
    private final List<String> subjects;

    ClassicKind(String label, String instruction, List<String> subjects) {
        this.label = label;
        this.instruction = instruction;
        this.subjects = subjects;
    }

    /** Shown to the candidate above the question. */
    public String label() {
        return label;
    }

    /** What the model should write, for the prompt. */
    String instruction() {
        return instruction;
    }

    /** Subjects to pick from; empty for {@link #SCENARIO}, whose story sets the subject. */
    List<String> subjects() {
        return subjects;
    }

    /** Only a scenario question starts with a story. */
    boolean hasStory() {
        return this == SCENARIO;
    }
}
