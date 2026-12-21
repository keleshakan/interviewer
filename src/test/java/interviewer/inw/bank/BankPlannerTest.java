package interviewer.inw.bank;

import interviewer.inw.assessment.GeneratedBatch.Kind;
import interviewer.inw.assessment.Seniority;
import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class BankPlannerTest {

    private final BankPlanner planner = new BankPlanner();

    private static BankCounts counts(Object... levelsAndCounts) {
        Map<Seniority, BankCounts.Level> levels = new EnumMap<>(Seniority.class);
        for (int i = 0; i < levelsAndCounts.length; i += 4) {
            levels.put((Seniority) levelsAndCounts[i], new BankCounts.Level((int) levelsAndCounts[i + 1],
                    (int) levelsAndCounts[i + 2], (int) levelsAndCounts[i + 3]));
        }
        return new BankCounts(levels);
    }

    @Test
    void picksTheCellThatIsEmptiestComparedWithItsAssessmentSize() {
        // story 3/3 = 1.0, code 3/3 = 1.0, concept 2/4 = 0.5
        BankCounts counts = counts(Seniority.MID, 3, 3, 2);

        BankPlanner.Cell cell = planner.next(counts, List.of(Seniority.MID), null, new Random(1)).orElseThrow();

        assertThat(cell).isEqualTo(new BankPlanner.Cell(Seniority.MID, Kind.CONCEPT));
    }

    @Test
    void sizeMattersNotTheRawCount() {
        // concept has the highest raw count (5) but 5/4 = 1.25; story 4/3 = 1.33, code 4/3
        BankCounts counts = counts(Seniority.JUNIOR, 4, 4, 5);

        assertThat(planner.next(counts, List.of(Seniority.JUNIOR), null, new Random(1)).orElseThrow().kind())
                .isEqualTo(Kind.CONCEPT);
    }

    @Test
    void rotatesOverTheSelectedLevelsOnly() {
        BankCounts counts = counts(Seniority.JUNIOR, 3, 3, 4, /**/ Seniority.MID, 0, 0, 0);

        BankPlanner.Cell cell = planner.next(counts, List.of(Seniority.JUNIOR, Seniority.MID), null,
                new Random(1)).orElseThrow();
        assertThat(cell.level()).isEqualTo(Seniority.MID);

        // SENIOR is empty too, but it was not selected
        for (long seed = 0; seed < 20; seed++) {
            assertThat(planner.next(counts, List.of(Seniority.JUNIOR, Seniority.MID), null, new Random(seed))
                    .orElseThrow().level()).isNotEqualTo(Seniority.SENIOR);
        }
    }

    @Test
    void aLevelAtItsTargetIsSkipped() {
        BankCounts counts = counts(Seniority.JUNIOR, 4, 3, 3, /**/ Seniority.MID, 0, 0, 0);

        // JUNIOR holds 10 multiple-choice questions (target 10), MID none
        for (long seed = 0; seed < 30; seed++) {
            BankPlanner.Cell cell = planner.next(counts, List.of(Seniority.JUNIOR, Seniority.MID), 10,
                    new Random(seed)).orElseThrow();
            assertThat(cell.level()).isEqualTo(Seniority.MID);
        }
    }

    @Test
    void nothingIsLeftWhenEveryLevelReachedItsTargets() {
        BankCounts counts = counts(Seniority.JUNIOR, 4, 3, 3);

        assertThat(planner.next(counts, List.of(Seniority.JUNIOR), 10, new Random(1))).isEmpty();
        assertThat(planner.next(counts, List.of(Seniority.JUNIOR), 11, new Random(1))).isPresent();
        assertThat(planner.next(counts, List.of(Seniority.JUNIOR), null, new Random(1))).isPresent();
    }

    @Test
    void tiesAreBrokenRandomly() {
        BankCounts empty = counts();
        Set<BankPlanner.Cell> seen = new HashSet<>();
        Random random = new Random(42);
        for (int i = 0; i < 200; i++) {
            seen.add(planner.next(empty, List.of(Seniority.JUNIOR, Seniority.MID), null, random)
                    .orElseThrow());
        }
        assertThat(seen).hasSize(6); // 2 levels x 3 kinds
    }

    @Test
    void theSameSeedGivesTheSameCell() {
        BankCounts empty = counts();
        assertThat(planner.next(empty, List.of(Seniority.SENIOR), null, new Random(5)))
                .isEqualTo(planner.next(empty, List.of(Seniority.SENIOR), null, new Random(5)));
    }
}
