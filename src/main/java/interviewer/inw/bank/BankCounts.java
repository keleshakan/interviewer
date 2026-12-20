package interviewer.inw.bank;

import interviewer.inw.assessment.Seniority;

import java.util.Map;

/** How many questions of each kind the bank holds per level, for choosing what to generate next. */
public record BankCounts(Map<Seniority, Level> levels) {

    public record Level(int story, int code, int concept, int coding) {

        public int mc() {
            return story + code + concept;
        }
    }

    /** Zero for a level that has nothing. */
    public Level of(Seniority seniority) {
        return levels.getOrDefault(seniority, new Level(0, 0, 0, 0));
    }
}
