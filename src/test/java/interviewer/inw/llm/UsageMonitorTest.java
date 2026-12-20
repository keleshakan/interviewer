package interviewer.inw.llm;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class UsageMonitorTest {

    /** A clock the test moves by hand. */
    static final class TestClock extends Clock {
        private volatile Instant now;

        TestClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }

    private static final Instant NOW = Instant.parse("2026-12-19T10:00:00Z");
    private static final long LATER = NOW.plus(Duration.ofHours(2)).getEpochSecond();

    private final JsonMapper mapper = JsonMapper.builder().build();
    private final TestClock clock = new TestClock(NOW);

    private JsonNode json(String text) {
        return mapper.readTree(text);
    }

    @Test
    void theWindowThatLimitsNowIsReadAsTheCliSource() {
        UsageMonitor monitor = new UsageMonitor(clock, 0);

        monitor.observeRateLimit(json("""
                {"rateLimitType": "five_hour", "utilization": 0.42, "resetsAt": %d, "status": "allowed"}
                """.formatted(LATER)));

        UsageMonitor.Snapshot snapshot = monitor.snapshot();
        assertThat(snapshot.source()).isEqualTo(UsageMonitor.Source.CLI);
        assertThat(snapshot.highest()).isCloseTo(0.42, within(1e-9));
        assertThat(snapshot.blockingWindow()).isEqualTo("five_hour");
        assertThat(snapshot.windows()).singleElement().satisfies(window -> {
            assertThat(window.name()).isEqualTo("five_hour");
            assertThat(window.resetsAt()).isEqualTo(Instant.ofEpochSecond(LATER));
            assertThat(window.status()).isEqualTo("allowed");
        });
        assertThat(snapshot.observedAt()).isEqualTo(NOW);
        assertThat(monitor.sawCliObservation()).isTrue();
    }

    @Test
    void entriesPerWindowGiveTheHighestWatchedOne() {
        UsageMonitor monitor = new UsageMonitor(clock, 0);

        monitor.observeRateLimit(json("""
                {"five_hour": {"utilization": 0.81, "resetsAt": %d, "status": "allowed_warning"},
                 "seven_day": {"utilization": 0.30, "resetsAt": %d, "status": "allowed"}}
                """.formatted(LATER, LATER + 86_400)));

        UsageMonitor.Snapshot snapshot = monitor.snapshot();
        assertThat(snapshot.highest()).isCloseTo(0.81, within(1e-9));
        assertThat(snapshot.blockingWindow()).isEqualTo("five_hour");
        assertThat(snapshot.windows()).hasSize(2);
    }

    @Test
    void windowsInAWindowsObjectOrArrayAreRead() {
        UsageMonitor inObject = new UsageMonitor(clock, 0);
        inObject.observeRateLimit(json("""
                {"windows": {"fiveHour": {"utilization": 0.5, "resetsAt": %d}}}""".formatted(LATER)));
        UsageMonitor inArray = new UsageMonitor(clock, 0);
        inArray.observeRateLimit(json("""
                {"unifiedWindows": [{"rateLimitType": "seven_day", "utilization": 0.6, "resetsAt": %d}]}"""
                .formatted(LATER)));

        assertThat(inObject.snapshot().blockingWindow()).isEqualTo("five_hour");
        assertThat(inObject.snapshot().highest()).isCloseTo(0.5, within(1e-9));
        assertThat(inArray.snapshot().blockingWindow()).isEqualTo("seven_day");
    }

    @Test
    void aWarningWithoutUtilizationIsALowerBound() {
        UsageMonitor monitor = new UsageMonitor(clock, 0);

        monitor.observeRateLimit(json("""
                {"rateLimitType": "five_hour", "status": "allowed_warning", "surpassedThreshold": 0.75,
                 "resetsAt": %d}""".formatted(LATER)));

        assertThat(monitor.snapshot().highest()).isCloseTo(0.75, within(1e-9));
    }

    @Test
    void aRejectedWindowCountsAsFull() {
        UsageMonitor monitor = new UsageMonitor(clock, 0);

        monitor.observeRateLimit(json("""
                {"rateLimitType": "seven_day", "status": "rejected", "resetsAt": %d}""".formatted(LATER)));

        assertThat(monitor.snapshot().highest()).isEqualTo(1.0);
        assertThat(monitor.snapshot().windows().get(0).status()).isEqualTo("rejected");
    }

    @Test
    void aWindowThatOnlyTheCliKnowsAboutButIsNotWatchedDoesNotDecide() {
        UsageMonitor monitor = new UsageMonitor(clock, 0);

        monitor.observeRateLimit(json("""
                {"rateLimitType": "seven_day_opus", "utilization": 0.99, "resetsAt": %d}""".formatted(LATER)));

        UsageMonitor.Snapshot snapshot = monitor.snapshot();
        assertThat(snapshot.source()).isEqualTo(UsageMonitor.Source.NONE);
        assertThat(snapshot.highest()).isEqualTo(UsageMonitor.NO_VALUE);
        assertThat(snapshot.windows()).hasSize(1);
    }

    @Test
    void aWindowThatHasResetIsIgnored() {
        UsageMonitor monitor = new UsageMonitor(clock, 0);
        monitor.observeRateLimit(json("""
                {"rateLimitType": "five_hour", "utilization": 0.9, "resetsAt": %d}""".formatted(LATER)));
        assertThat(monitor.snapshot().source()).isEqualTo(UsageMonitor.Source.CLI);

        clock.advance(Duration.ofHours(3));

        UsageMonitor.Snapshot snapshot = monitor.snapshot();
        assertThat(snapshot.source()).isEqualTo(UsageMonitor.Source.NONE);
        assertThat(snapshot.windows()).isEmpty();
        assertThat(snapshot.observedAt()).isNull();
    }

    @Test
    void anExpiredWindowFallsBackToTheEstimateWhenThereIsABudget() {
        UsageMonitor monitor = new UsageMonitor(clock, 10);
        monitor.observeRateLimit(json("""
                {"rateLimitType": "five_hour", "utilization": 0.9, "resetsAt": %d}""".formatted(LATER)));
        monitor.recordCost(2.0);

        clock.advance(Duration.ofHours(3));

        UsageMonitor.Snapshot snapshot = monitor.snapshot();
        assertThat(snapshot.source()).isEqualTo(UsageMonitor.Source.ESTIMATE);
        assertThat(snapshot.highest()).isCloseTo(0.2, within(1e-9));
    }

    @Test
    void aResetTimeInMillisecondsIsUnderstood() {
        UsageMonitor monitor = new UsageMonitor(clock, 0);

        monitor.observeRateLimit(json("""
                {"rateLimitType": "five_hour", "utilization": 0.1, "resetsAt": %d}""".formatted(LATER * 1000)));

        assertThat(monitor.snapshot().windows().get(0).resetsAt()).isEqualTo(Instant.ofEpochSecond(LATER));
    }

    @Test
    void aReadingWithoutAResetTimeExpiresAfterAnHour() {
        UsageMonitor monitor = new UsageMonitor(clock, 0);
        monitor.observeRateLimit(json("""
                {"rateLimitType": "five_hour", "utilization": 0.9}"""));
        assertThat(monitor.snapshot().highest()).isCloseTo(0.9, within(1e-9));

        clock.advance(Duration.ofMinutes(61));

        assertThat(monitor.snapshot().source()).isEqualTo(UsageMonitor.Source.NONE);
    }

    @Test
    void theEstimateIsTheCostOfTheLastFiveHoursOverTheBudget() {
        UsageMonitor monitor = new UsageMonitor(clock, 10);
        monitor.recordCost(2.0);
        monitor.recordCost(3.0);

        UsageMonitor.Snapshot snapshot = monitor.snapshot();

        assertThat(snapshot.source()).isEqualTo(UsageMonitor.Source.ESTIMATE);
        assertThat(snapshot.highest()).isCloseTo(0.5, within(1e-9));
        assertThat(snapshot.windows()).singleElement().satisfies(window -> {
            assertThat(window.name()).isEqualTo("estimate");
            assertThat(window.resetsAt()).isNull();
        });
        assertThat(monitor.sawCliObservation()).isFalse();
    }

    @Test
    void costsOlderThanFiveHoursAreDropped() {
        UsageMonitor monitor = new UsageMonitor(clock, 10);
        monitor.recordCost(4.0);
        clock.advance(Duration.ofHours(4));
        monitor.recordCost(1.0);
        assertThat(monitor.snapshot().highest()).isCloseTo(0.5, within(1e-9));

        clock.advance(Duration.ofHours(2));

        assertThat(monitor.snapshot().highest()).isCloseTo(0.1, within(1e-9));
    }

    @Test
    void withoutABudgetOrAReadingThereIsNoGauge() {
        UsageMonitor monitor = new UsageMonitor(clock, 0);
        monitor.recordCost(5.0);

        UsageMonitor.Snapshot snapshot = monitor.snapshot();

        assertThat(snapshot.source()).isEqualTo(UsageMonitor.Source.NONE);
        assertThat(snapshot.highest()).isEqualTo(UsageMonitor.NO_VALUE);
        assertThat(snapshot.blockingWindow()).isNull();
    }

    @Test
    void theCliReadingBeatsTheEstimate() {
        UsageMonitor monitor = new UsageMonitor(clock, 10);
        monitor.recordCost(9.0);
        monitor.observeRateLimit(json("""
                {"rateLimitType": "five_hour", "utilization": 0.3, "resetsAt": %d}""".formatted(LATER)));

        assertThat(monitor.snapshot().source()).isEqualTo(UsageMonitor.Source.CLI);
        assertThat(monitor.snapshot().highest()).isCloseTo(0.3, within(1e-9));
    }

    @Test
    void unreadableInputIsIgnored() {
        UsageMonitor monitor = new UsageMonitor(clock, 0);

        monitor.observeRateLimit(null);
        monitor.observeRateLimit(json("[1, 2]"));
        monitor.observeRateLimit(json("\"text\""));
        monitor.observeRateLimit(json("{}"));
        monitor.observeRateLimit(json("{\"rateLimitType\": \"five_hour\", \"utilization\": \"lots\"}"));
        monitor.observeRateLimit(json("{\"five_hour\": 7, \"windows\": 3}"));
        monitor.recordCost(Double.NaN);
        monitor.recordCost(-1);

        assertThat(monitor.sawCliObservation()).isFalse();
        assertThat(monitor.snapshot().source()).isEqualTo(UsageMonitor.Source.NONE);
    }

    @Test
    void theLatestReadingOfAWindowWins() {
        UsageMonitor monitor = new UsageMonitor(clock, 0);
        monitor.observeRateLimit(json("""
                {"rateLimitType": "five_hour", "utilization": 0.7, "resetsAt": %d}""".formatted(LATER)));
        monitor.observeRateLimit(json("""
                {"rateLimitType": "five_hour", "utilization": 0.2, "resetsAt": %d}""".formatted(LATER)));

        assertThat(monitor.snapshot().highest()).isCloseTo(0.2, within(1e-9));
        assertThat(monitor.snapshot().windows()).hasSize(1);
    }

    @Test
    void listenersGetAFreshSnapshotAfterEveryReadingAndABrokenOneDoesNotHurt() {
        UsageMonitor monitor = new UsageMonitor(clock, 0);
        java.util.List<Double> seen = new java.util.ArrayList<>();
        monitor.addListener(snapshot -> {
            throw new IllegalStateException("broken listener");
        });
        monitor.addListener(snapshot -> seen.add(snapshot.highest()));

        monitor.observeRateLimit(json("""
                {"rateLimitType": "five_hour", "utilization": 0.96, "resetsAt": %d}""".formatted(LATER)));
        monitor.observeRateLimit(json("{\"five_hour\": 7}")); // unreadable: no new reading, no call

        assertThat(seen).hasSize(1);
        assertThat(seen.get(0)).isCloseTo(0.96, within(1e-9));
    }

    @Test
    void listenersAreAlsoToldWhenTheEstimateMoves() {
        UsageMonitor monitor = new UsageMonitor(clock, 10);
        java.util.List<Double> seen = new java.util.ArrayList<>();
        monitor.addListener(snapshot -> seen.add(snapshot.highest()));

        monitor.recordCost(9.6);

        assertThat(seen).hasSize(1);
        assertThat(seen.get(0)).isCloseTo(0.96, within(1e-9));
    }

    @Test
    void onlyTheConfiguredWindowsDecide() {
        UsageMonitor monitor = new UsageMonitor(clock, 0, "five_hour");
        monitor.observeRateLimit(json("""
                {"five_hour": {"utilization": 0.2, "resetsAt": %d}, "seven_day": {"utilization": 0.9, "resetsAt": %d}}
                """.formatted(LATER, LATER)));

        assertThat(monitor.snapshot().highest()).isCloseTo(0.2, within(1e-9));
    }
}
