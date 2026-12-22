package interviewer.inw.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;

class SecurityConfigTest {

    @Test
    void onlyTheAppsOwnOriginIsAllowedByCors() {
        var configuration = new SecurityConfig().corsConfigurationSource()
                .getCorsConfiguration(new MockHttpServletRequest("GET", "/api/anything"));

        assertThat(configuration.getAllowedOrigins()).containsExactly("http://localhost:8090");
    }
}
