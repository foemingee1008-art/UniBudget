package my.unibudget.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.ZoneId;
import my.unibudget.config.AppProperties;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

/**
 * Staging returned 500 on every AI call that reached ILMU: a key pasted with a trailing newline made the HTTP
 * header invalid, and that error escaped the fallback. Values are now trimmed and every client error falls back.
 */
class IlmuConfigTest {

    static AppProperties props(String key) {
        return new AppProperties(ZoneId.of("Asia/Kuala_Lumpur"), null,
                new AppProperties.Ilmu(" http://127.0.0.1:9 \n", key, " ilmu-glm-5.3-flash\n", Duration.ofSeconds(2),
                        "\"ilmu-vision-v1.3\"", "ilmu-asr-v4.2 "));
    }

    @Test
    void pastedValuesAreTrimmed() {
        AppProperties.Ilmu c = props("  sk-test-123\r\n").ilmu();
        assertThat(c.apiKey()).isEqualTo("sk-test-123");
        assertThat(c.baseUrl()).isEqualTo("http://127.0.0.1:9");
        assertThat(c.model()).isEqualTo("ilmu-glm-5.3-flash");
        assertThat(c.visionModel()).isEqualTo("ilmu-vision-v1.3");
        assertThat(c.asrModel()).isEqualTo("ilmu-asr-v4.2");
        assertThat(props(" \n").ilmu().enabled()).isFalse();
    }

    @Test
    void anyClientFailureBecomesAiUnavailableNotA500() {
        // An embedded newline cannot be trimmed away and still makes the header invalid: it must fall back.
        IlmuChatClient client = new IlmuChatClient(props("sk-a\nb"), RestClient.builder());
        assertThatThrownBy(() -> client.complete("s", "u", 5)).isInstanceOf(AiUnavailableException.class);
        assertThatThrownBy(() -> client.completeWithImage("s", "u", new byte[] {1}, "image/png", 5,
                Duration.ofSeconds(2))).isInstanceOf(AiUnavailableException.class);
        assertThatThrownBy(() -> client.transcribe(new byte[] {1}, "clip.wav", "en", Duration.ofSeconds(2)))
                .isInstanceOf(AiUnavailableException.class);
    }
}
