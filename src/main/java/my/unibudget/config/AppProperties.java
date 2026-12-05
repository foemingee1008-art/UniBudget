package my.unibudget.config;

import java.time.Duration;
import java.time.ZoneId;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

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

        /**
         * Values pasted into a hosting dashboard often carry a trailing newline, space or quotes; a newline in the
         * key makes every HTTP request fail before it is sent. Trim them here, once.
         */
        @ConstructorBinding
        public Ilmu {
            baseUrl = clean(baseUrl);
            apiKey = clean(apiKey);
            model = clean(model);
            visionModel = clean(visionModel);
            asrModel = clean(asrModel);
        }

        static String clean(String v) {
            if (v == null) {
                return null;
            }
            String s = v.strip();
            if (s.length() >= 2 && (s.startsWith("\"") && s.endsWith("\"") || s.startsWith("'") && s.endsWith("'"))) {
                s = s.substring(1, s.length() - 1).strip();
            }
            return s;
        }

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
