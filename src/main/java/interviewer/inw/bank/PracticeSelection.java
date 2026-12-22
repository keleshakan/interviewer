package interviewer.inw.bank;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/** Chooses the questions of a practice session. Pure, so it is tested without a database. */
final class PracticeSelection {

    private PracticeSelection() {
    }

    /**
     * Per topic the questions are ordered unseen first (assessments and practice both count as seen), then by how
     * often the user was served them, least first; equal ones in random order. The topics then take turns, in random
     * order, until {@code count} questions are chosen or everything is used.
     *
     * @param timesServed question id to the times the user was served it in assessments plus practice; absent = never
     * @return the chosen ids in the order the questions are asked
     */
    static List<Long> select(Collection<McRef> candidates, Map<Long, Integer> timesServed, int count, Random random) {
        Map<String, List<McRef>> byTopic = new LinkedHashMap<>();
        for (McRef ref : candidates) {
            byTopic.computeIfAbsent(ref.topic(), topic -> new ArrayList<>()).add(ref);
        }
        List<List<McRef>> queues = new ArrayList<>();
        for (List<McRef> group : byTopic.values()) {
            List<McRef> sorted = new ArrayList<>(group);
            // Shuffle first: the sort is stable, so ties stay in the shuffled order.
            Collections.shuffle(sorted, random);
            sorted.sort(Comparator.comparingInt(ref -> timesServed.getOrDefault(ref.id(), 0)));
            queues.add(sorted);
        }
        Collections.shuffle(queues, random);

        List<Long> chosen = new ArrayList<>();
        int round = 0;
        while (chosen.size() < count) {
            boolean any = false;
            for (List<McRef> queue : queues) {
                if (round < queue.size() && chosen.size() < count) {
                    chosen.add(queue.get(round).id());
                    any = true;
                }
            }
            if (!any) {
                break;
            }
            round++;
        }
        return chosen;
    }
}
