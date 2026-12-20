package interviewer.inw.bank;

import interviewer.inw.assessment.Seniority;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** A unique-index race and other failed inserts, which a real database rarely lets a test provoke. */
class QuestionBankRaceTest {

    private final BankMultipleChoiceRepository mc = mock(BankMultipleChoiceRepository.class);
    private final BankCodingQuestionRepository coding = mock(BankCodingQuestionRepository.class);
    private final QuestionBank bank = new QuestionBank(mc, coding,
            Clock.fixed(Instant.parse("2026-12-19T10:00:00Z"), ZoneOffset.UTC), "test-model");

    private static McItem item(String question) {
        return new McItem("concept", "PREDICT_OUTPUT", false, "Collections", null, null, question,
                List.of("A", "B", "C", "D"), "Because.", false);
    }

    @Test
    void aRaceOnTheUniqueIndexCountsAsADuplicateAndTheBatchGoesOn() {
        when(mc.existsByContentHash(any())).thenReturn(false, true, false);
        when(mc.save(any())).thenThrow(new DataIntegrityViolationException("unique")).thenAnswer(i -> i.getArgument(0));

        SaveResult result = bank.saveMultipleChoice(Seniority.MID, List.of(item("First question text?"),
                item("A completely different second question about threads?")));

        assertThat(result).isEqualTo(new SaveResult(1, 1));
    }

    @Test
    void anotherFailedInsertIsNeitherSavedNorADuplicate() {
        when(mc.existsByContentHash(any())).thenReturn(false);
        when(mc.save(any())).thenThrow(new DataIntegrityViolationException("too long"));

        SaveResult result = bank.saveMultipleChoice(Seniority.MID, List.of(item("Question text?")));

        assertThat(result).isEqualTo(new SaveResult(0, 0));
    }
}
