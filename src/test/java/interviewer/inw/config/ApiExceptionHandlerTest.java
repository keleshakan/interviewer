package interviewer.inw.config;

import interviewer.inw.llm.LlmException;
import interviewer.inw.user.UnknownUserException;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpStatus;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.FieldError;
import org.springframework.validation.ObjectError;
import org.springframework.web.bind.MethodArgumentNotValidException;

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
    void aFailedValidationAnswersWithTheFirstFieldMessage() throws Exception {
        var errors = new BeanPropertyBindingResult(new Object(), "request");
        errors.addError(new FieldError("request", "username", "Username is required"));
        errors.addError(new FieldError("request", "password", "Password is required"));

        var response = handler.handleInvalid(invalid(errors));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody()).isEqualTo(Map.of("message", "Username is required"));
    }

    @Test
    void aFailedValidationWithoutAFieldErrorGetsAGenericMessage() throws Exception {
        var errors = new BeanPropertyBindingResult(new Object(), "request");
        errors.addError(new ObjectError("request", "Passwords differ"));

        var response = handler.handleInvalid(invalid(errors));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody()).isEqualTo(Map.of("message", "The request is not valid."));
    }

    private static MethodArgumentNotValidException invalid(BeanPropertyBindingResult errors) throws Exception {
        return new MethodArgumentNotValidException(
                new MethodParameter(ApiExceptionHandlerTest.class.getDeclaredMethod("target", String.class), 0),
                errors);
    }

    @SuppressWarnings("unused")
    private void target(String body) {
    }

    @Test
    void anUnknownUserIsToldToSignInAgainWithoutNamingThem() {
        var response = handler.handleUnknownUser(new UnknownUserException("alice"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(response.getBody()).isEqualTo(Map.of("message", "Please sign in again."));
    }
}
