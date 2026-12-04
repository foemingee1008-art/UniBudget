package my.unibudget.config;

import java.time.Duration;
import java.time.ZoneId;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Typed view of the {@code unibudget.*} settings in application.yml. Secrets come from env vars only. */
@ConfigurationProperties("unibudget")
public record AppProperties(ZoneId zone, Supabase supabase, Ilmu ilmu) {

    public record Supabase(String url, String anonKey) {
    }

    /**
     * ILMU exposes an OpenAI-compatible API. A blank key disables AI features. {@code model} is the text model,
     * {@code visionModel} reads receipts and screenshots, {@code asrModel} transcribes speech.
     */
    public record Ilmu(String baseUrl, String apiKey, String model, Duration timeout, String visionModel,
                       String asrModel) {

        public Ilmu(String baseUrl, String apiKey, String model, Duration timeout) {
            this(baseUrl, apiKey, model, timeout, "ilmu-vision-v1.3", "ilmu-asr-v4.2");
        }

        public boolean enabled() {
            return apiKey != null && !apiKey.isBlank();
        }

        @Override
        public String toString() {
            return "Ilmu[baseUrl=" + baseUrl + ", model=" + model + ", visionModel=" + visionModel
                    + ", asrModel=" + asrModel + ", apiKey=" + (enabled() ? "***" : "<unset>") + "]";
        }
    }
}
