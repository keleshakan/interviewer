package interviewer.inw.llm;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CutOffRetryTest {

    private static LlmClient.Prompt prompt(int maxTokens) {
        return new LlmClient.Prompt("system", "user", "test", Map.of(), maxTokens);
    }

    /** Fails with a cut-off for the first {@code cutOffs} calls, then answers. */
    private static final class FakeLlm extends LlmClient {
        final List<Integer> limits = new ArrayList<>();
        private int cutOffs;
        private RuntimeException other;

        FakeLlm(int cutOffs) {
            super("claude", "test-model", Duration.ofSeconds(1));
            this.cutOffs = cutOffs;
        }

        @Override
        public <T> T chat(Prompt prompt, Class<T> type) {
            limits.add(prompt.maxTokens());
            if (other != null) {
                throw other;
            }
            if (cutOffs-- > 0) {
                throw new LlmCutOffException("cut off");
            }
            return type.cast("answer");
        }
    }

    @Test
    void retriesOnceWithADoubledLimitAfterACutOff() {
        FakeLlm llm = new FakeLlm(1);

        assertThat(llm.chatRetryingCutOff(prompt(6000), String.class)).isEqualTo("answer");
        assertThat(llm.limits).containsExactly(6000, 12000);
    }

    @Test
    void failsWhenTheRetryIsCutOffToo() {
        FakeLlm llm = new FakeLlm(2);

        assertThatThrownBy(() -> llm.chatRetryingCutOff(prompt(6000), String.class))
                .isInstanceOf(LlmCutOffException.class);
        assertThat(llm.limits).containsExactly(6000, 12000);
    }

    @Test
    void theRetryLimitIsCapped() {
        FakeLlm llm = new FakeLlm(1);

        llm.chatRetryingCutOff(prompt(25000), String.class);

        assertThat(llm.limits).containsExactly(25000, LlmClient.MAX_RETRY_TOKENS);
    }

    @Test
    void doesNotRetryOtherFailures() {
        FakeLlm llm = new FakeLlm(0);
        llm.other = new LlmException("The request to the model was interrupted.");

        assertThatThrownBy(() -> llm.chatRetryingCutOff(prompt(6000), String.class)).isSameAs(llm.other);
        assertThat(llm.limits).hasSize(1);
    }

    @Test
    void doesNotRetryWhenTheThreadWasInterrupted() {
        FakeLlm llm = new FakeLlm(1);
        Thread.currentThread().interrupt();
        try {
            assertThatThrownBy(() -> llm.chatRetryingCutOff(prompt(6000), String.class))
                    .isInstanceOf(LlmCutOffException.class);
        } finally {
            Thread.interrupted();
        }
        assertThat(llm.limits).hasSize(1);
    }
}
