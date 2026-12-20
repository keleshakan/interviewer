package interviewer.inw.assessment;

import java.util.Map;
import java.util.Optional;

/**
 * A short "what to cover" text for topics the model needs help with. Only the newer topics have one; the older ones
 * are well known to the model. Used for story and concept questions only (these topics have no code theme).
 */
final class TopicGuides {

    private static final Map<String, String> GUIDES = Map.of(
            "Security", "Authentication and authorization, password hashing, JWT and sessions, OWASP Top 10 "
                    + "(injection, XSS, CSRF), HTTPS/TLS basics, secrets handling and Spring Security concepts. "
                    + "Junior: the basics of each threat; mid: how Spring Security and tokens behave; senior: "
                    + "trade-offs, threat modelling, token lifecycle.",
            "Messaging & Distributed Systems", "Kafka and RabbitMQ semantics (partitions, consumer groups, "
                    + "acknowledgements), delivery guarantees, idempotency, ordering, retries and timeouts, eventual "
                    + "consistency, CAP, the outbox pattern. Junior: queue versus topic and why retries duplicate; "
                    + "mid: idempotent consumers and ordering; senior: consistency trade-offs and failure modes.",
            "Build & DevOps", "Maven and Gradle (scopes, dependency conflicts, build lifecycle), Docker images and "
                    + "layers, CI/CD pipelines, configuration and the twelve-factor app, health checks, "
                    + "logs/metrics/tracing. Junior: what each tool does; mid: dependency and image behaviour; "
                    + "senior: pipeline and rollout trade-offs.");

    private TopicGuides() {
    }

    static Optional<String> of(String topic) {
        return Optional.ofNullable(GUIDES.get(topic));
    }

    /** For the test that checks every key is a real topic. */
    static java.util.Set<String> topics() {
        return GUIDES.keySet();
    }
}
