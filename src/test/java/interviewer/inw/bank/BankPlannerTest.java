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
        for (int i = 0; i < levelsAndCounts.length; i += 5) {
            levels.put((Seniority) levelsAndCounts[i], new BankCounts.Level((int) levelsAndCounts[i + 1],
                    (int) levelsAndCounts[i + 2], (int) levelsAndCounts[i + 3], (int) levelsAndCounts[i + 4]));
        }
        return new BankCounts(levels);
    }

    @Test
    void picksTheCellThatIsEmptiestComparedWithItsAssessmentSize() {
        // story 3/3 = 1.0, code 3/3 = 1.0, concept 2/4 = 0.5, coding 2/2 = 1.0
        BankCounts counts = counts(Seniority.MID, 3, 3, 2, 2);

        BankPlanner.Cell cell = planner.next(counts, List.of(Seniority.MID), null, null, new Random(1)).orElseThrow();

        assertThat(cell).isEqualTo(new BankPlanner.Cell(Seniority.MID, Kind.CONCEPT));
    }

    @Test
    void sizeMattersNotTheRawCount() {
        // coding has the lowest raw count (3) but 3/2 = 1.5; story 4/3 = 1.33, code 4/3, concept 5/4 = 1.25
        BankCounts counts = counts(Seniority.JUNIOR, 4, 4, 5, 3);

        assertThat(planner.next(counts, List.of(Seniority.JUNIOR), null, null, new Random(1)).orElseThrow().kind())
                .isEqualTo(Kind.CONCEPT);
    }

    @Test
    void rotatesOverTheSelectedLevelsOnly() {
        BankCounts counts = counts(Seniority.JUNIOR, 3, 3, 4, 2, /**/ Seniority.MID, 0, 0, 0, 0);

        BankPlanner.Cell cell = planner.next(counts, List.of(Seniority.JUNIOR, Seniority.MID), null, null,
                new Random(1)).orElseThrow();
        assertThat(cell.level()).isEqualTo(Seniority.MID);

        // SENIOR is empty too, but it was not selected
        for (long seed = 0; seed < 20; seed++) {
            assertThat(planner.next(counts, List.of(Seniority.JUNIOR, Seniority.MID), null, null, new Random(seed))
                    .orElseThrow().level()).isNotEqualTo(Seniority.SENIOR);
        }
    }

    @Test
    void aLevelAtItsTargetIsSkippedPerKind() {
        BankCounts counts = counts(Seniority.JUNIOR, 4, 3, 3, 0, /**/ Seniority.MID, 0, 0, 0, 0);

        // JUNIOR holds 10 multiple-choice questions (target 10) but no coding question (target 5)
        for (long seed = 0; seed < 30; seed++) {
            BankPlanner.Cell cell = planner.next(counts, List.of(Seniority.JUNIOR), 10, 5, new Random(seed))
                    .orElseThrow();
            assertThat(cell).isEqualTo(new BankPlanner.Cell(Seniority.JUNIOR, Kind.CODING));
        }
    }

    @Test
    void nothingIsLeftWhenEveryLevelReachedItsTargets() {
        BankCounts counts = counts(Seniority.JUNIOR, 4, 3, 3, 2);

        assertThat(planner.next(counts, List.of(Seniority.JUNIOR), 10, 2, new Random(1))).isEmpty();
        assertThat(planner.next(counts, List.of(Seniority.JUNIOR), 10, null, new Random(1))).isPresent();
        assertThat(planner.next(counts, List.of(Seniority.JUNIOR), null, null, new Random(1))).isPresent();
    }

    @Test
    void tiesAreBrokenRandomly() {
        BankCounts empty = counts();
        Set<BankPlanner.Cell> seen = new HashSet<>();
        Random random = new Random(42);
        for (int i = 0; i < 200; i++) {
            seen.add(planner.next(empty, List.of(Seniority.JUNIOR, Seniority.MID), null, null, random)
                    .orElseThrow());
        }
        assertThat(seen).hasSize(8); // 2 levels x 4 kinds
    }

    @Test
    void theSameSeedGivesTheSameCell() {
        BankCounts empty = counts();
        assertThat(planner.next(empty, List.of(Seniority.SENIOR), null, null, new Random(5)))
                .isEqualTo(planner.next(empty, List.of(Seniority.SENIOR), null, null, new Random(5)));
    }
}
