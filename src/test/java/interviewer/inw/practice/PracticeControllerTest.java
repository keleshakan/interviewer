package interviewer.inw.practice;

import interviewer.inw.assessment.AssessmentController;
import interviewer.inw.bank.PracticeBank;
import interviewer.inw.bank.PracticeQuestion;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpSession;

import java.security.Principal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PracticeControllerTest {

    private final PracticeBank bank = mock(PracticeBank.class);
    private final PracticeController controller = new PracticeController(new PracticeService(bank));
    private final Principal ada = () -> "ada";

    private void bankHolds() {
        when(bank.pick(any(), any(), anyInt(), anyString())).thenReturn(List.of(new PracticeQuestion(1L, "Collections",
                null, "", "Question?", List.of("a", "b", "c", "d"), 2, "Explanation")));
    }

    private static PracticeController.StartRequest request() {
        return new PracticeController.StartRequest("mid", null, 1);
    }

    @Test
    void startIsRefusedWhileAnAssessmentRunsAndAllowedOnceItIsGone() {
        bankHolds();
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(AssessmentController.SESSION_KEY, new Object());

        PracticeException refused = null;
        try {
            controller.start(request(), session, ada);
        } catch (PracticeException e) {
            refused = e;
        }
        assertThat(refused).isNotNull();
        ResponseEntity<Map<String, String>> answer = controller.handle(refused);
        assertThat(answer.getStatusCode().value()).isEqualTo(409);
        assertThat(answer.getBody()).containsEntry("message",
                "Finish or leave your running assessment before practising.");
        assertThat(answer.getHeaders().getCacheControl()).contains("no-store");
        assertThat(session.getAttribute(PracticeController.SESSION_KEY)).isNull();

        // Submitting or ending an assessment removes the attribute.
        session.removeAttribute(AssessmentController.SESSION_KEY);
        assertThat(controller.start(request(), session, ada).getStatusCode().value()).isEqualTo(200);
        assertThat(session.getAttribute(PracticeController.SESSION_KEY)).isNotNull();
    }

    @Test
    void errorAnswersCarryNoStore() {
        assertThat(controller.handle(PracticeException.badRequest("Nope.")).getHeaders().getCacheControl())
                .contains("no-store");
        ResponseEntity<Map<String, String>> unreadable = controller.unreadable(
                new org.springframework.http.converter.HttpMessageNotReadableException("bad",
                        new org.springframework.mock.http.MockHttpInputMessage(new byte[0])),
                new org.springframework.mock.web.MockHttpServletRequest("POST", "/api/practice/start"));
        assertThat(unreadable.getStatusCode().value()).isEqualTo(400);
        assertThat(unreadable.getHeaders().getCacheControl()).contains("no-store");
        assertThat(unreadable.getBody().get("message")).contains("level, topics and count");
    }

    @Test
    void anUnreadableAnswerBodyHasItsOwnMessage() {
        ResponseEntity<Map<String, String>> unreadable = controller.unreadable(
                new org.springframework.http.converter.HttpMessageNotReadableException("bad",
                        new org.springframework.mock.http.MockHttpInputMessage(new byte[0])),
                new org.springframework.mock.web.MockHttpServletRequest("POST", "/api/practice/answer"));
        assertThat(unreadable.getStatusCode().value()).isEqualTo(400);
        assertThat(unreadable.getBody()).containsEntry("message", "The answer could not be read.");
    }
}
