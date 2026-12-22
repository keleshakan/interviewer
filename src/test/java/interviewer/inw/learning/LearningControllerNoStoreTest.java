package interviewer.inw.learning;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class LearningControllerNoStoreTest {

    @Test
    void theOverviewIsNotCached() {
        var controller = new LearningController(mock(LearningService.class));

        var response = controller.overview(() -> "ada");

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getCacheControl()).contains("no-store");
    }
}
