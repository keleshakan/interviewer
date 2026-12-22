package interviewer.inw.practice;

import interviewer.inw.bank.PracticeBank;
import interviewer.inw.bank.PracticeQuestion;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.lang.reflect.Field;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The start response must carry nothing that reveals the answer; the key comes only with the answer to a question. */
class PracticeNoLeakTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void theStartResponseHasNoKeyExplanationOrBankId() {
        PracticeBank bank = mock(PracticeBank.class);
        when(bank.pick(any(), any(), anyInt(), anyString())).thenReturn(List.of(new PracticeQuestion(987654L,
                "Collections", null, null, "Which one?", List.of("opt-a", "opt-b", "opt-c", "opt-d"), 2,
                "EXPLANATION_MARKER")));

        String json = JSON.writeValueAsString(new PracticeService(bank).start("ada", "mid", null, 1).view());

        assertThat(json).contains("Which one?", "opt-a", "opt-d", "sessionId")
                .doesNotContain("EXPLANATION_MARKER", "987654")
                .doesNotContainIgnoringCase("correct")
                .doesNotContainIgnoringCase("explanation")
                .doesNotContainIgnoringCase("bankId");
    }

    @Test
    void theAnswerResponseCarriesTheKeyOfThatQuestionOnly() {
        PracticeBank bank = mock(PracticeBank.class);
        when(bank.pick(any(), any(), anyInt(), anyString())).thenReturn(List.of(
                new PracticeQuestion(1L, "Collections", null, null, "One?", List.of("a", "b", "c", "d"), 1, "EXPL_ONE"),
                new PracticeQuestion(2L, "Collections", null, null, "Two?", List.of("a", "b", "c", "d"), 3, "EXPL_TWO")));
        PracticeService service = new PracticeService(bank);
        QuizSession session = service.start("ada", "mid", null, 2).session();

        String json = JSON.writeValueAsString(service.answer(session, "ada", session.id(), 1, 0));

        assertThat(json).contains("EXPL_ONE").doesNotContain("EXPL_TWO").doesNotContain("bankId");
    }

    @Test
    void practiceNeverWritesQuestionAttempts() {
        // Practice answers must not enter the assessment history: nothing in the practice classes may hold a
        // learning-package collaborator (repository or service) that could save an attempt.
        for (Class<?> type : List.of(PracticeService.class, PracticeController.class, PracticeBank.class)) {
            for (Field field : type.getDeclaredFields()) {
                assertThat(field.getType().getPackageName()).as(type.getSimpleName() + "." + field.getName())
                        .isNotEqualTo("interviewer.inw.learning");
            }
        }
    }
}
