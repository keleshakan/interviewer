package interviewer.inw.controller;

import interviewer.inw.user.User;
import interviewer.inw.user.UserService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import jakarta.validation.Validation;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpStatus;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.beanvalidation.SpringValidatorAdapter;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AuthControllerTest {

    private final UserService userService = mock(UserService.class);
    private final AuthenticationManager authenticationManager = mock(AuthenticationManager.class);
    private final AuthController controller = new AuthController(userService, authenticationManager);
    private final MockHttpServletRequest request = new MockHttpServletRequest();
    private final MockHttpServletResponse response = new MockHttpServletResponse();

    @BeforeEach
    void aValidLogin() {
        when(authenticationManager.authenticate(any())).thenReturn(
                UsernamePasswordAuthenticationToken.authenticated("alice", "pw", List.of()));
        when(userService.findByUsername("alice")).thenReturn(new User("alice", "hash"));
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void loginWithAnExistingSessionChangesTheSessionIdAndDropsTheOldAttributes() {
        var session = request.getSession();
        String before = session.getId();
        session.setAttribute("currentAssessment", "alice's assessment");
        session.setAttribute("generationJob", "job-1");
        session.setAttribute("assessmentFocus", "log");
        session.setAttribute("quizSession", "alice-practice");

        var result = controller.login(login(), request, response);

        assertThat(result.getStatusCode()).isEqualTo(HttpStatus.OK);
        var after = request.getSession(false);
        assertThat(after.getId()).isNotEqualTo(before);
        assertThat(after.getAttribute("currentAssessment")).isNull();
        assertThat(after.getAttribute("generationJob")).isNull();
        assertThat(after.getAttribute("assessmentFocus")).isNull();
        assertThat(after.getAttribute("quizSession")).isNull();
    }

    @Test
    void theSignedInContextIsSavedInTheSessionAfterLogin() {
        request.getSession().setAttribute("currentAssessment", "old");

        controller.login(login(), request, response);

        var saved = new org.springframework.security.web.context.HttpSessionSecurityContextRepository()
                .loadDeferredContext(request).get();
        assertThat(saved.getAuthentication()).isNotNull();
        assertThat(saved.getAuthentication().getName()).isEqualTo("alice");
    }

    @Test
    void loginWithoutASessionStillSucceeds() {
        var result = controller.login(login(), request, response);

        assertThat(result.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void loginWithoutAUsernameOrPasswordIsRefusedWith401() {
        for (String[] pair : new String[][]{{null, "pw"}, {"alice", null}, {"", "pw"}, {"  ", "pw"}, {"alice", ""}}) {
            AuthController.LoginRequest login = new AuthController.LoginRequest();
            login.setUsername(pair[0]);
            login.setPassword(pair[1]);

            var result = controller.login(login, request, response);

            assertThat(result.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
            assertThat((Map<Object, Object>) result.getBody()).containsEntry("success", false)
                    .containsEntry("message", "Invalid username or password");
        }
        verify(authenticationManager, never()).authenticate(any());
    }

    @Test
    void aShortLegacyPasswordStillLogsIn() {
        when(authenticationManager.authenticate(any())).thenReturn(
                UsernamePasswordAuthenticationToken.authenticated("nimda", "nimda", List.of()));
        when(userService.findByUsername("nimda")).thenReturn(new User("nimda", "hash"));
        AuthController.LoginRequest login = new AuthController.LoginRequest();
        login.setUsername("nimda");
        login.setPassword("nimda");

        assertThat(controller.login(login, request, response).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void registrationMessagesNameTheFirstProblem() {
        assertThat(messageFor("ab", "password1")).isEqualTo("Username must be 3 to 50 characters");
        assertThat(messageFor("a".repeat(51), "password1")).isEqualTo("Username must be 3 to 50 characters");
        assertThat(messageFor("bad name!", "password1"))
                .isEqualTo("Username can only contain letters, digits, dots, underscores and hyphens");
        assertThat(messageFor("   ", "password1")).isEqualTo("Username is required");
        assertThat(messageFor(null, "password1")).isEqualTo("Username is required");
        assertThat(messageFor("alice", "short")).isEqualTo("Password must be 8 to 72 characters");
        assertThat(messageFor("alice", "p".repeat(73))).isEqualTo("Password must be 8 to 72 characters");
        assertThat(messageFor("alice", "        ")).isEqualTo("Password is required");
        assertThat(messageFor("alice", null)).isEqualTo("Password is required");
        assertThat(messageFor("ab", "x")).as("username is reported before password")
                .isEqualTo("Username must be 3 to 50 characters");
        assertThat(messageFor("Al.ice_-1", "password1")).as("a valid request").isNull();
    }

    @Test
    void invalidRegistrationAnswers400InTheAuthShape() throws Exception {
        var result = controller.handleInvalid(violation("ab", "short"));

        assertThat(result.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(result.getBody()).containsEntry("success", false)
                .containsEntry("message", "Username must be 3 to 50 characters");
    }

    @Test
    void aPasswordOver72BytesIsRefused() {
        AuthController.RegistrationRequest r = registration("alice", "é".repeat(40));

        var result = controller.register(r);

        assertThat(result.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat((Map<Object, Object>) result.getBody()).containsEntry("message", "Password must be 8 to 72 characters");
        verify(userService, never()).register(any(), any());
    }

    private String messageFor(String username, String password) {
        try {
            MethodArgumentNotValidException e = violation(username, password);
            return e.getBindingResult().getErrorCount() == 0 ? null : controller.handleInvalid(e).getBody()
                    .get("message").toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private MethodArgumentNotValidException violation(String username, String password) throws Exception {
        AuthController.RegistrationRequest r = registration(username, password);
        BeanPropertyBindingResult errors = new BeanPropertyBindingResult(r, "registrationRequest");
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            new SpringValidatorAdapter(factory.getValidator()).validate(r, errors);
        }
        return new MethodArgumentNotValidException(
                new MethodParameter(AuthController.class.getMethod("register", AuthController.RegistrationRequest.class), 0),
                errors);
    }

    private static AuthController.RegistrationRequest registration(String username, String password) {
        AuthController.RegistrationRequest r = new AuthController.RegistrationRequest();
        r.setUsername(username);
        r.setPassword(password);
        r.setConfirmPassword(password);
        return r;
    }

    private static AuthController.LoginRequest login() {
        AuthController.LoginRequest login = new AuthController.LoginRequest();
        login.setUsername("alice");
        login.setPassword("pw");
        return login;
    }
}
