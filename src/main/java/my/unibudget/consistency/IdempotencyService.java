package my.unibudget.consistency;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import my.unibudget.common.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Idempotency-Key handling (contract v0.1 §02, schema §05). Required on create, confirmation, import and
 * allocation routes. For one account, the same key + same route + same payload within 24 hours returns the
 * original result without repeating the write; the same key with a different payload gets 409.
 *
 * <p>The key row and the financial write are committed in ONE database transaction: either both happen or
 * neither. Errors are not remembered, so a request that failed (e.g. a stale revision) can be retried with the
 * same key. A concurrent duplicate waits on the key row and then replays the first result.
 */
@Service
public class IdempotencyService {

    public static final String HEADER = "Idempotency-Key";
    public static final Duration RETENTION = Duration.ofHours(24);
    static final String REPLAY_HEADER = "Idempotent-Replayed";
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9._:-]{8,128}");

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final JsonMapper json;

    public IdempotencyService(JdbcClient jdbc, TransactionTemplate tx, JsonMapper json) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.json = json;
    }

    /** What a write produced: the HTTP status and the response body object. */
    public record Result(HttpStatus status, Object body) {
    }

    /**
     * Runs {@code write} at most once per (user, key) and returns the JSON response, fresh or replayed.
     *
     * @param route       stable route name, e.g. "POST /transactions"
     * @param requestBody the parsed request; its canonical JSON is part of the payload fingerprint
     * @param write       the financial write; runs inside this method's database transaction
     */
    public ResponseEntity<String> execute(UUID userId, String key, String route, Object requestBody,
                                          Supplier<Result> write) {
        if (key == null || !KEY.matcher(key).matches()) {
            throw ApiException.badRequest("IDEMPOTENCY_KEY_REQUIRED",
                    "Send an Idempotency-Key header (8-128 characters: letters, digits, . _ : -).");
        }
        String hash = fingerprint(route, requestBody);
        return tx.execute(status -> {
            jdbc.sql("delete from mutation_keys where user_id = :u and key = :k and expires_at < now()")
                    .param("u", userId).param("k", key).update();
            int inserted = jdbc.sql("""
                    insert into mutation_keys (user_id, key, route, payload_hash, status_code, response_body, expires_at)
                    values (:u, :k, :route, :hash, 0, '', now() + make_interval(secs => :secs))
                    on conflict (user_id, key) do nothing""")
                    .param("u", userId).param("k", key).param("route", route).param("hash", hash)
                    .param("secs", RETENTION.toSeconds())
                    .update();
            if (inserted == 0) {
                return replay(userId, key, route, hash);
            }
            Result result = write.get();
            String body = json.writeValueAsString(result.body());
            jdbc.sql("update mutation_keys set status_code = :code, response_body = :body where user_id = :u and key = :k")
                    .param("code", result.status().value()).param("body", body)
                    .param("u", userId).param("k", key)
                    .update();
            return ResponseEntity.status(result.status()).contentType(MediaType.APPLICATION_JSON).body(body);
        });
    }

    private ResponseEntity<String> replay(UUID userId, String key, String route, String hash) {
        record Stored(String route, String payloadHash, int statusCode, String responseBody) {
        }
        Optional<Stored> stored = jdbc.sql("select route, payload_hash, status_code, response_body from mutation_keys"
                        + " where user_id = :u and key = :k")
                .param("u", userId).param("k", key)
                .query(Stored.class)
                .optional();
        Stored s = stored.orElseThrow(() -> ApiException.conflict("IDEMPOTENCY_IN_PROGRESS",
                "The same request is still being processed. Retry shortly."));
        if (!s.route().equals(route) || !s.payloadHash().equals(hash)) {
            throw ApiException.conflict("IDEMPOTENCY_KEY_REUSED",
                    "This Idempotency-Key was already used for a different request. Use a new key.");
        }
        if (s.statusCode() == 0) {
            throw ApiException.conflict("IDEMPOTENCY_IN_PROGRESS",
                    "The same request is still being processed. Retry shortly.");
        }
        return ResponseEntity.status(s.statusCode())
                .contentType(MediaType.APPLICATION_JSON)
                .header(REPLAY_HEADER, "true")
                .body(s.responseBody());
    }

    String fingerprint(String route, Object requestBody) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(
                    (route + "\n" + json.writeValueAsString(requestBody)).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Housekeeping: removes expired keys. Safe to call any time. */
    public int purgeExpired() {
        return jdbc.sql("delete from mutation_keys where expires_at < now()").update();
    }
}
