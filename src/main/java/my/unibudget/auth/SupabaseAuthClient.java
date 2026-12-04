package my.unibudget.auth;

import java.util.Map;
import java.util.UUID;
import my.unibudget.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;

/**
 * Server-side calls to Supabase Auth (GoTrue). Supabase issues and rotates the tokens; this backend never
 * stores passwords or tokens and never logs request bodies.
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

    /** Tokens plus the Supabase user they belong to. */
    public record Session(String accessToken, String refreshToken, long expiresIn,
                          UUID userId, String email, String metadataName) {
    }

    public Session signUp(String email, String password, String name) {
        JsonNode body = post("/signup", Map.of("email", email, "password", password, "data", Map.of("name", name)), null);
        if (body.path("access_token").isMissingNode() || body.path("access_token").isNull()) {
            // Email confirmation is enabled in Supabase; no session is issued until the email is confirmed.
            throw SupabaseAuthException.confirmationRequired();
        }
        return session(body);
    }

    public Session signIn(String email, String password) {
        return session(post("/token?grant_type=password", Map.of("email", email, "password", password), null));
    }

    public Session refresh(String refreshToken) {
        return session(post("/token?grant_type=refresh_token", Map.of("refresh_token", refreshToken), null));
    }

    /** Revokes the session that issued this access token (and its refresh tokens). */
    public void signOut(String accessToken) {
        post("/logout?scope=local", Map.of(), accessToken);
    }

    /**
     * Sends the password-reset email. Supabase answers the same way whether or not the account exists, so the
     * caller cannot use this to discover registered emails.
     */
    public void requestPasswordReset(String email) {
        post("/recover", Map.of("email", email), null);
    }

    /**
     * Completes a reset with the code from the email: verifies the single-use, expiring recovery code, sets the
     * new password, then signs out every session of that account (a stolen session ends with the reset).
     */
    public void resetPassword(String email, String code, String newPassword) {
        JsonNode verified = post("/verify", Map.of("type", "recovery", "email", email, "token", code), null);
        String access = verified.path("access_token").asString(null);
        if (access == null) {
            throw SupabaseAuthException.invalidResetCode();
        }
        try {
            http.put().uri("/user").contentType(MediaType.APPLICATION_JSON)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + access)
                    .body(Map.of("password", newPassword)).retrieve().toBodilessEntity();
        } catch (HttpStatusCodeException e) {
            throw translate(e, "/user");
        } catch (RestClientException e) {
            log.warn("Supabase Auth unreachable: {}", e.getClass().getSimpleName());
            throw SupabaseAuthException.unavailable();
        }
        post("/logout?scope=global", Map.of(), access);
    }

    private JsonNode post(String path, Object payload, String bearer) {
        try {
            RestClient.RequestBodySpec spec = http.post().uri(path).contentType(MediaType.APPLICATION_JSON);
            if (bearer != null) {
                spec = spec.header(HttpHeaders.AUTHORIZATION, "Bearer " + bearer);
            }
            JsonNode body = spec.body(payload).retrieve().body(JsonNode.class);
            return body == null ? tools.jackson.databind.node.JsonNodeFactory.instance.objectNode() : body;
        } catch (HttpStatusCodeException e) {
            throw translate(e, path);
        } catch (RestClientException e) {
            log.warn("Supabase Auth unreachable: {}", e.getClass().getSimpleName());
            throw SupabaseAuthException.unavailable();
        }
    }

    static SupabaseAuthException translate(HttpStatusCodeException e, String path) {
        String body = e.getResponseBodyAsString();
        int status = e.getStatusCode().value();
        if (status == 429 || body.contains("over_request_rate_limit") || body.contains("over_email_send_rate_limit")) {
            return SupabaseAuthException.rateLimited();
        }
        if (status >= 500) {
            return SupabaseAuthException.unavailable();
        }
        if (body.contains("user_already_exists") || body.contains("email_exists") || body.contains("already registered")) {
            return SupabaseAuthException.emailTaken();
        }
        if (body.contains("same_password")) {
            return SupabaseAuthException.samePassword();
        }
        if (path.equals("/verify")) {
            return SupabaseAuthException.invalidResetCode();
        }
        if (body.contains("weak_password")) {
            return SupabaseAuthException.weakPassword();
        }
        if (body.contains("email_address_invalid") || body.contains("validation_failed")) {
            return SupabaseAuthException.invalidEmail();
        }
        if (body.contains("email_not_confirmed")) {
            return SupabaseAuthException.confirmationRequired();
        }
        if (path.contains("grant_type=refresh_token")) {
            return SupabaseAuthException.invalidRefreshToken();
        }
        return SupabaseAuthException.invalidCredentials();
    }

    private static Session session(JsonNode body) {
        JsonNode user = body.path("user");
        String id = user.path("id").asString(null);
        String access = body.path("access_token").asString(null);
        String refresh = body.path("refresh_token").asString(null);
        if (id == null || access == null || refresh == null) {
            throw SupabaseAuthException.unavailable();
        }
        return new Session(access, refresh, body.path("expires_in").asLong(3600),
                UUID.fromString(id), user.path("email").asString(""),
                user.path("user_metadata").path("name").asString(null));
    }
}
