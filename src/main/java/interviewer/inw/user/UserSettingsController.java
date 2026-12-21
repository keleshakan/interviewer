package interviewer.inw.user;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;

/** The signed-in user's settings. A change applies to assessments started after it. */
@RestController
@RequestMapping("/api/settings")
public class UserSettingsController {

    private final UserService userService;

    public UserSettingsController(UserService userService) {
        this.userService = userService;
    }

    @GetMapping
    public UserSettings get(Principal principal) {
        return userService.settings(principal.getName());
    }

    @PutMapping
    public UserSettings update(@RequestBody UserSettings settings, Principal principal) {
        return userService.updateSettings(principal.getName(), settings);
    }
}
