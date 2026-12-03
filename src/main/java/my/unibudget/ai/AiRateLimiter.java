package my.unibudget.ai;

import java.time.Clock;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import my.unibudget.common.ApiException;
import org.springframework.stereotype.Component;

/**
 * Per-user sliding-window limit for /ai/* routes, protecting the ILMU quota and credit (ILMU spec v0.1 §07:
 * "add per-user rate and token budgets"). In-memory: suitable for the single staging instance.
 */
@Component
public class AiRateLimiter {

    private final Clock clock;
    private final Map<String, Deque<Long>> windows = new ConcurrentHashMap<>();

    public AiRateLimiter(Clock clock) {
        this.clock = clock;
    }

    /** @throws ApiException 429 RATE_LIMITED when more than {@code maxPerMinute} calls were made in the last minute */
    public void check(UUID userId, String route, int maxPerMinute) {
        long now = clock.millis();
        Deque<Long> q = windows.computeIfAbsent(userId + "|" + route, k -> new ArrayDeque<>());
        synchronized (q) {
            while (!q.isEmpty() && now - q.peekFirst() >= 60_000) {
                q.pollFirst();
            }
            if (q.size() >= maxPerMinute) {
                throw new ApiException(429, "RATE_LIMITED", "Too many AI requests. Please wait a moment and try again.");
            }
            q.addLast(now);
        }
    }
}
