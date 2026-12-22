package interviewer.inw.config;

import interviewer.inw.llm.LlmException;
import interviewer.inw.user.UnknownUserException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ApiExceptionHandlerTest {

    private final ApiExceptionHandler handler = new ApiExceptionHandler();

    @Test
    void claudeFailuresAreABadGatewayWithTheirMessage() {
        var response = handler.handleLlmError(new LlmException("Cannot reach the Claude API."));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
        assertThat(response.getBody()).isEqualTo(Map.of("message", "Cannot reach the Claude API."));
    }

    @Test
    void anUnknownUserIsToldToSignInAgainWithoutNamingThem() {
        var response = handler.handleUnknownUser(new UnknownUserException("alice"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(response.getBody()).isEqualTo(Map.of("message", "Please sign in again."));
    }
}
