package my.unibudget.consistency;

import java.util.UUID;
import my.unibudget.common.ConflictException;
import my.unibudget.common.NotFoundException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Per-account revision (contract v0.1 §02, schema §08): every financial write sends the revision it was based
 * on. Inside the write's database transaction we lock the account's profile row, compare, apply the change,
 * and increment the revision exactly once. A stale write gets 409 STALE_REVISION and changes nothing.
 *
 * <p>Usage, inside one {@code @Transactional} service method:
 * <pre>
 *   guard.lockAndCheck(userId, expectedRevision);
 *   ... apply the change ...
 *   long newRevision = guard.bump(userId);
 * </pre>
 * Holding the row lock until commit serialises concurrent writes for one account.
 */
@Component
public class RevisionGuard {

    private final JdbcClient jdbc;

    public RevisionGuard(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** @return the current revision; throws if it differs from {@code expectedRevision} */
    @Transactional(propagation = Propagation.MANDATORY)
    public long lockAndCheck(UUID userId, long expectedRevision) {
        long current = lock(userId);
        if (current != expectedRevision) {
            throw new ConflictException("STALE_REVISION", "Refresh and review the change again.");
        }
        return current;
    }

    /** Locks the account row without a stale check (for writes that do not carry expectedRevision). */
    @Transactional(propagation = Propagation.MANDATORY)
    public long lock(UUID userId) {
        return jdbc.sql("select revision from financial_profiles where user_id = :userId for update")
                .param("userId", userId)
                .query(Long.class)
                .optional()
                .orElseThrow(() -> new NotFoundException("Account"));
    }

    /** Increments the revision once for the current write; call after the change, before commit. */
    @Transactional(propagation = Propagation.MANDATORY)
    public long bump(UUID userId) {
        return jdbc.sql("update financial_profiles set revision = revision + 1, updated_at = now()"
                        + " where user_id = :userId returning revision")
                .param("userId", userId)
                .query(Long.class)
                .single();
    }

    /** Current revision for read responses. */
    public long current(UUID userId) {
        return jdbc.sql("select revision from financial_profiles where user_id = :userId")
                .param("userId", userId)
                .query(Long.class)
                .optional()
                .orElseThrow(() -> new NotFoundException("Account"));
    }
}
