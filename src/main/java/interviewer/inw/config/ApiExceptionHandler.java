package interviewer.inw.config;

import interviewer.inw.llm.LlmException;
import interviewer.inw.user.UnknownUserException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;

/**
 * One place that turns failures into the {"message": ...} body the pages read. A controller can still
 * declare its own handler for a case that needs a different body; that one wins for its controller.
 */
@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(LlmException.class)
    public ResponseEntity<Map<String, String>> handleLlmError(LlmException e) {
        return body(HttpStatus.BAD_GATEWAY, e.getMessage());
    }

    /** The session names a user that no longer exists: the page has to sign in again. */
    @ExceptionHandler(UnknownUserException.class)
    public ResponseEntity<Map<String, String>> handleUnknownUser(UnknownUserException e) {
        return body(HttpStatus.UNAUTHORIZED, "Please sign in again.");
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, String>> handleInvalid(MethodArgumentNotValidException e) {
        FieldError first = e.getBindingResult().getFieldError();
        return body(HttpStatus.BAD_REQUEST, first != null && first.getDefaultMessage() != null
                ? first.getDefaultMessage() : "The request is not valid.");
    }

    private static ResponseEntity<Map<String, String>> body(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("message", message));
    }
}
