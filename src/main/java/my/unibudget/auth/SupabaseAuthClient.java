package my.unibudget.auth;

import java.util.Map;
import java.util.UUID;
import my.unibudget.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;

/**
 * Server-side calls to Supabase Auth (GoTrue). The browser never talks to Supabase directly. Passwords are
 * forwarded once over HTTPS and never stored or logged by UniBudget.
 */
@Component
public class SupabaseAuthClient {

    private static final Logger log = LoggerFactory.getLogger(SupabaseAuthClient.class);

    private final RestClient http;

    public SupabaseAuthClient(AppProperties properties, RestClient.Builder builder) {
        this.http = builder
                .baseUrl(properties.supabase().url() + "/auth/v1")
                .defaultHeader("apikey", properties.supabase().anonKey())
                .build();
    }

    /** @return the signed-in user */
    public AppUser signIn(String email, String password) {
        JsonNode body = post("/token?grant_type=password", email, password, "Incorrect email or password.");
        return toUser(body.path("user"));
    }

    /**
     * Creates the account. With email confirmation disabled in Supabase (demo setting), Supabase returns a
     * session immediately and the user is signed in.
     *
     * @throws SupabaseAuthException if confirmation is still required or the sign-up was rejected
     */
    public AppUser signUp(String email, String password) {
        JsonNode body = post("/signup", email, password, "Could not create the account.");
        if (body.path("access_token").isMissingNode() || body.path("access_token").isNull()) {
            throw new SupabaseAuthException("Check your inbox to confirm your email, then sign in.");
        }
        return toUser(body.path("user"));
    }

    private JsonNode post(String path, String email, String password, String fallbackMessage) {
        try {
            JsonNode body = http.post()
                    .uri(path)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("email", email, "password", password))
                    .retrieve()
                    .body(JsonNode.class);
            if (body == null) {
                throw new SupabaseAuthException(fallbackMessage);
            }
            return body;
        } catch (HttpClientErrorException e) {
            throw new SupabaseAuthException(friendly(e, fallbackMessage));
        } catch (RestClientException e) {
            log.warn("Supabase Auth unreachable: {}", e.getClass().getSimpleName());
            throw new SupabaseAuthException("Sign-in service is unavailable. Please try again shortly.");
        }
    }

    private static String friendly(HttpClientErrorException e, String fallback) {
        String body = e.getResponseBodyAsString();
        if (body.contains("already registered") || body.contains("user_already_exists")) {
            return "An account with this email already exists. Please sign in.";
        }
        if (body.contains("weak_password") || body.contains("Password should be")) {
            return "Please choose a stronger password (at least 8 characters).";
        }
        if (body.contains("email_not_confirmed")) {
            return "Please confirm your email first.";
        }
        if (e.getStatusCode().value() == 429) {
            return "Too many attempts. Please wait a minute and try again.";
        }
        return fallback;
    }

    private static AppUser toUser(JsonNode user) {
        String id = user.path("id").asString(null);
        if (id == null) {
            throw new SupabaseAuthException("Sign-in failed. Please try again.");
        }
        return new AppUser(UUID.fromString(id), user.path("email").asString(""));
    }
}
