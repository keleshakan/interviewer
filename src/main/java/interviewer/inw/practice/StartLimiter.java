package interviewer.inw.practice;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Limits how many sessions one user may start per rolling hour. In memory: a restart resets it, which is acceptable.
 * Practice and review each own one, so using up one does not block the other.
 */
final class StartLimiter {

    private static final Duration WINDOW = Duration.ofHours(1);
    /** Above this many tracked users, idle entries of everyone are dropped, so the map cannot grow without bound. */
    private static final int SWEEP_SIZE = 1000;

    private final int maxPerHour;
    private final Clock clock;
    /** Start times per user in the last hour, oldest first. */
    private final ConcurrentHashMap<String, Deque<Instant>> starts = new ConcurrentHashMap<>();

    StartLimiter(int maxPerHour, Clock clock) {
        this.maxPerHour = maxPerHour;
        this.clock = clock;
    }

    /** Counts this start in the user's rolling hour; false when the limit is already used up. */
    boolean allow(String username) {
        Instant now = clock.instant();
        Instant cutoff = now.minus(WINDOW);
        boolean[] allowed = {false};
        starts.compute(username, (name, times) -> {
            Deque<Instant> recent = pruned(times, cutoff);
            if (recent.size() < maxPerHour) {
                recent.addLast(now);
                allowed[0] = true;
            }
            return recent.isEmpty() ? null : recent;
        });
        if (starts.size() > SWEEP_SIZE) {
            for (String name : starts.keySet()) {
                starts.computeIfPresent(name, (n, times) -> {
                    Deque<Instant> recent = pruned(times, cutoff);
                    return recent.isEmpty() ? null : recent;
                });
            }
        }
        return allowed[0];
    }

    private static Deque<Instant> pruned(Deque<Instant> times, Instant cutoff) {
        Deque<Instant> recent = times == null ? new ArrayDeque<>() : times;
        while (!recent.isEmpty() && !recent.peekFirst().isAfter(cutoff)) {
            recent.pollFirst();
        }
        return recent;
    }
}
