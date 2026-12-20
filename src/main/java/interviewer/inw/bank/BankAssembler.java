package interviewer.inw.bank;

import interviewer.inw.assessment.AssessmentPart;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.function.ToIntFunction;
import java.util.function.ToLongFunction;

/**
 * Chooses the twelve stored questions of one assessment: 3 story, 3 code and 4 concept questions with ten different
 * topics, kinds that differ inside a group, at most one "what is wrong" question per group, and 2 coding questions
 * with different patterns. Pure (no database), so the rules are tested without one.
 *
 * <p>Two passes: the first uses only questions the user was not served, the second may repeat up to
 * {@code maxSeen} of them. In both, the least used questions come first and equals are in random order, so the bank is
 * used evenly. A depth-first search with a step budget finds the first complete choice.
 */
final class BankAssembler {

    static final int STORY = 3;
    static final int CODE = 3;
    static final int CONCEPT = 4;
    static final int CODING = 2;
    /** Candidates tried before the search gives up; keeps a hopeless bank from costing real time. */
    static final int STEP_BUDGET = 20_000;

    /** Ids in the order chosen; {@code seen} is how many of them the user was served before. */
    record Selection(List<Long> story, List<Long> code, List<Long> concept, List<Long> coding, int seen) {
    }

    private BankAssembler() {
    }

    static Optional<Selection> select(List<McRef> mc, List<CodingRef> coding, Set<Long> servedMc,
                                      Set<Long> servedCoding, int maxSeen, Random random) {
        return select(mc, coding, servedMc, servedCoding, maxSeen, AssessmentPart.all(), random);
    }

    /**
     * Only the {@code wanted} groups are chosen; the others stay empty in the result. Topics differ across all the
     * chosen groups, so what the bank supplies never repeats a topic.
     */
    static Optional<Selection> select(List<McRef> mc, List<CodingRef> coding, Set<Long> servedMc,
                                      Set<Long> servedCoding, int maxSeen, Set<AssessmentPart> wanted,
                                      Random random) {
        if (wanted.isEmpty() || wanted.contains(AssessmentPart.CODING) && coding.size() < CODING
                || mc.size() < choiceCount(wanted)) {
            return Optional.empty();
        }
        Optional<Selection> unseen = search(mc, coding, servedMc, servedCoding, 0, wanted, random);
        if (unseen.isPresent() || maxSeen <= 0) {
            return unseen;
        }
        return search(mc, coding, servedMc, servedCoding, maxSeen, wanted, random);
    }

    /** How many multiple-choice questions the wanted groups hold. */
    private static int choiceCount(Set<AssessmentPart> wanted) {
        return (wanted.contains(AssessmentPart.STORY) ? STORY : 0) + (wanted.contains(AssessmentPart.CODE) ? CODE : 0)
                + (wanted.contains(AssessmentPart.CONCEPT) ? CONCEPT : 0);
    }

    private static Optional<Selection> search(List<McRef> mc, List<CodingRef> coding, Set<Long> servedMc,
                                              Set<Long> servedCoding, int seenBudget, Set<AssessmentPart> wanted,
                                              Random random) {
        Map<AssessmentPart, List<McRef>> groups = new EnumMap<>(AssessmentPart.class);
        // The shuffles happen in this fixed order, so a seed gives the same result as before for the whole assessment.
        for (Map.Entry<AssessmentPart, String> group : List.of(Map.entry(AssessmentPart.STORY, "story"),
                Map.entry(AssessmentPart.CODE, "code"), Map.entry(AssessmentPart.CONCEPT, "concept"))) {
            if (wanted.contains(group.getKey())) {
                List<McRef> candidates = candidates(group.getValue(), mc, servedMc, seenBudget, random);
                if (!enough(candidates, Search.sizeOf(group.getKey()))) {
                    return Optional.empty();
                }
                groups.put(group.getKey(), candidates);
            }
        }
        List<CodingRef> patterns = List.of();
        if (wanted.contains(AssessmentPart.CODING)) {
            patterns = ordered(coding, servedCoding, seenBudget, random, CodingRef::timesUsed, CodingRef::id);
            if (patterns.stream().map(CodingRef::pattern).distinct().count() < CODING) {
                return Optional.empty();
            }
        }
        Set<String> topics = new HashSet<>();
        groups.values().forEach(group -> group.forEach(q -> topics.add(q.topic())));
        if (topics.size() < choiceCount(wanted)) {
            return Optional.empty();
        }
        return new Search(groups, patterns, wanted.contains(AssessmentPart.CODING), servedMc, servedCoding,
                seenBudget).run();
    }

    /** Enough questions with enough different kinds for a group of {@code size}. */
    private static boolean enough(List<McRef> group, int size) {
        return group.stream().map(McRef::kind).distinct().count() >= size;
    }

    private static List<McRef> candidates(String group, List<McRef> mc, Set<Long> served, int seenBudget,
                                          Random random) {
        return ordered(mc.stream().filter(q -> group.equals(q.group())).toList(), served, seenBudget, random,
                McRef::timesUsed, McRef::id);
    }

    /** Shuffled, then unseen before seen and least used first (the sort is stable, so equals stay random). */
    private static <T> List<T> ordered(List<T> all, Set<Long> served, int seenBudget, Random random,
                                       ToIntFunction<T> timesUsed,
                                       ToLongFunction<T> id) {
        List<T> list = new ArrayList<>(all);
        if (seenBudget == 0) {
            list.removeIf(q -> served.contains(id.applyAsLong(q)));
        }
        // Sort the input first, so the same seed gives the same result whatever order the database returned.
        list.sort(Comparator.comparingLong(id));
        Collections.shuffle(list, random);
        list.sort(Comparator.comparingInt((T q) -> served.contains(id.applyAsLong(q)) ? 1 : 0)
                .thenComparingInt(timesUsed));
        return list;
    }

    /** The depth-first search over the slots of the wanted groups: code, story, concept, then coding. */
    private static final class Search {

        /** Code first: its themes have the fewest topics. */
        private static final List<AssessmentPart> ORDER = List.of(AssessmentPart.CODE, AssessmentPart.STORY,
                AssessmentPart.CONCEPT);

        private final List<AssessmentPart> parts = new ArrayList<>();
        private final List<List<McRef>> groups = new ArrayList<>();
        private final List<CodingRef> coding;
        private final boolean wantCoding;
        private final Set<Long> servedMc;
        private final Set<Long> servedCoding;
        private final int seenBudget;

        private int steps;
        private int seen;
        private final Set<String> topics = new HashSet<>();
        private final List<List<McRef>> chosen = new ArrayList<>();
        private final List<CodingRef> chosenCoding = new ArrayList<>();

        Search(Map<AssessmentPart, List<McRef>> candidates, List<CodingRef> coding, boolean wantCoding,
               Set<Long> servedMc, Set<Long> servedCoding, int seenBudget) {
            for (AssessmentPart part : ORDER) {
                if (candidates.containsKey(part)) {
                    parts.add(part);
                    groups.add(candidates.get(part));
                    chosen.add(new ArrayList<>());
                }
            }
            this.coding = coding;
            this.wantCoding = wantCoding;
            this.servedMc = servedMc;
            this.servedCoding = servedCoding;
            this.seenBudget = seenBudget;
        }

        static int sizeOf(AssessmentPart part) {
            return switch (part) {
                case CODE -> CODE;
                case STORY -> STORY;
                default -> CONCEPT;
            };
        }

        Optional<Selection> run() {
            boolean found = groups.isEmpty() ? fillCoding(0) : fillGroup(0, 0, 0);
            if (!found) {
                return Optional.empty();
            }
            return Optional.of(new Selection(idsOf(AssessmentPart.STORY), idsOf(AssessmentPart.CODE),
                    idsOf(AssessmentPart.CONCEPT), chosenCoding.stream().map(CodingRef::id).toList(), seen));
        }

        private List<Long> idsOf(AssessmentPart part) {
            int index = parts.indexOf(part);
            return index < 0 ? List.of() : ids(chosen.get(index));
        }

        /** Picks the next question of group {@code g}, from candidate index {@code from} on (no permutations). */
        private boolean fillGroup(int g, int count, int from) {
            if (count == sizeOf(parts.get(g))) {
                if (g < groups.size() - 1) {
                    return fillGroup(g + 1, 0, 0);
                }
                return !wantCoding || fillCoding(0);
            }
            List<McRef> candidates = groups.get(g);
            List<McRef> picked = chosen.get(g);
            for (int i = from; i < candidates.size(); i++) {
                if (++steps > STEP_BUDGET) {
                    return false;
                }
                McRef q = candidates.get(i);
                boolean wasServed = servedMc.contains(q.id());
                if (topics.contains(q.topic()) || (wasServed && seen >= seenBudget)
                        || picked.stream().anyMatch(p -> p.kind().equals(q.kind())
                        || p.asksWhatIsWrong() && q.asksWhatIsWrong())) {
                    continue;
                }
                topics.add(q.topic());
                picked.add(q);
                seen += wasServed ? 1 : 0;
                if (fillGroup(g, count + 1, i + 1)) {
                    return true;
                }
                seen -= wasServed ? 1 : 0;
                picked.removeLast();
                topics.remove(q.topic());
                if (steps > STEP_BUDGET) {
                    return false;
                }
            }
            return false;
        }

        private boolean fillCoding(int from) {
            if (chosenCoding.size() == CODING) {
                return true;
            }
            for (int i = from; i < coding.size(); i++) {
                if (++steps > STEP_BUDGET) {
                    return false;
                }
                CodingRef q = coding.get(i);
                boolean wasServed = servedCoding.contains(q.id());
                if ((wasServed && seen >= seenBudget)
                        || chosenCoding.stream().anyMatch(p -> p.pattern().equals(q.pattern()))) {
                    continue;
                }
                chosenCoding.add(q);
                seen += wasServed ? 1 : 0;
                if (fillCoding(i + 1)) {
                    return true;
                }
                seen -= wasServed ? 1 : 0;
                chosenCoding.removeLast();
                if (steps > STEP_BUDGET) {
                    return false;
                }
            }
            return false;
        }

        private static List<Long> ids(List<McRef> questions) {
            return questions.stream().map(McRef::id).toList();
        }
    }
}
