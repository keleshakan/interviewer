package interviewer.inw.bank;

import interviewer.inw.assessment.GeneratedBatch.Kind;
import interviewer.inw.assessment.Seniority;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Random;

/**
 * Chooses what the next batch writes. Every batch fills the cell (level and kind) that is emptiest compared with the
 * size it has in one assessment (3 story, 3 code, 4 concept, 2 coding), so the bank stays usable for building whole
 * assessments and no level or kind is left behind.
 */
final class BankPlanner {

    record Cell(Seniority level, Kind kind) {
    }

    /** How many questions of a kind one assessment holds. */
    static int perAssessment(Kind kind) {
        return switch (kind) {
            case STORY, CODE -> 3;
            case CONCEPT -> 4;
            case CODING -> 2;
        };
    }

    /**
     * @return the next cell, or empty when every selected level has reached its targets
     */
    Optional<Cell> next(BankCounts counts, List<Seniority> levels, Integer targetMc, Integer targetCoding,
                        Random random) {
        List<Cell> best = new ArrayList<>();
        double lowest = Double.MAX_VALUE;
        for (Seniority level : levels) {
            BankCounts.Level have = counts.of(level);
            for (Kind kind : Kind.values()) {
                boolean coding = kind == Kind.CODING;
                Integer target = coding ? targetCoding : targetMc;
                if (target != null && (coding ? have.coding() : have.mc()) >= target) {
                    continue;
                }
                double score = (double) count(have, kind) / perAssessment(kind);
                if (score < lowest - 1e-9) {
                    lowest = score;
                    best.clear();
                }
                if (Math.abs(score - lowest) <= 1e-9) {
                    best.add(new Cell(level, kind));
                }
            }
        }
        return best.isEmpty() ? Optional.empty() : Optional.of(best.get(random.nextInt(best.size())));
    }

    private static int count(BankCounts.Level have, Kind kind) {
        return switch (kind) {
            case STORY -> have.story();
            case CODE -> have.code();
            case CONCEPT -> have.concept();
            case CODING -> have.coding();
        };
    }
}
