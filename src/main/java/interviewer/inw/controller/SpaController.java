package interviewer.inw.controller;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

// Vue Router uses HTML5 history, so a refresh on these URLs must still serve the SPA shell.
@Controller
public class SpaController {

    @GetMapping({"/login", "/register", "/dashboard", "/settings", "/learn", "/interview/**",
            "/results/**", "/progress", "/practice", "/review"})
    public String forward() {
        return "forward:/index.html";
    }
}
