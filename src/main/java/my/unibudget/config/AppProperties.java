package my.unibudget.config;

import java.time.Duration;
import java.time.ZoneId;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Typed view of the {@code unibudget.*} settings in application.yml. Secrets come from env vars only. */
@ConfigurationProperties("unibudget")
public record AppProperties(ZoneId zone, Supabase supabase, Ilmu ilmu) {

    public record Supabase(String url, String anonKey) {
    }

    /** ILMU exposes an OpenAI-compatible chat completions API. A blank key disables AI features. */
    public record Ilmu(String baseUrl, String apiKey, String model, Duration timeout) {

        public boolean enabled() {
            return apiKey != null && !apiKey.isBlank();
        }

        @Override
        public String toString() {
            return "Ilmu[baseUrl=" + baseUrl + ", model=" + model + ", apiKey=" + (enabled() ? "***" : "<unset>") + "]";
        }
    }
}
