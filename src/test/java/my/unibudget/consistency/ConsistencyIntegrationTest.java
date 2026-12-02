package my.unibudget.consistency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import my.unibudget.common.ApiException;
import my.unibudget.common.ConflictException;
import my.unibudget.support.TestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Revision and Idempotency-Key guarantees against a real PostgreSQL with the production migrations.
 * The "write" used here is a balance adjustment row, standing in for any financial write.
 */
class ConsistencyIntegrationTest {

    JdbcClient jdbc;
    TransactionTemplate tx;
    RevisionGuard revisions;
    IdempotencyService idempotency;

    @BeforeEach
    void database() {
        jdbc = TestDatabase.jdbc();   // skips the test with a reason if no PostgreSQL is available
        tx = TestDatabase.tx();
        revisions = new RevisionGuard(jdbc);
        idempotency = new IdempotencyService(jdbc, tx, JsonMapper.builder().build());
    }

    record Body(long amountSen, String reason) {
    }

    /** A financial write: check revision, insert an adjustment, bump revision. */
    IdempotencyService.Result write(UUID user, long expectedRevision, Body body, AtomicInteger runs) {
        runs.incrementAndGet();
        revisions.lockAndCheck(user, expectedRevision);
        jdbc.sql("insert into balance_adjustments (user_id, delta_sen, reason, revision) values (:u, :d, :r, :rev)")
                .param("u", user).param("d", body.amountSen()).param("r", body.reason())
                .param("rev", expectedRevision + 1).update();
        long rev = revisions.bump(user);
        return new IdempotencyService.Result(HttpStatus.CREATED, Map.of("revision", rev, "deltaSen", body.amountSen()));
    }

    int adjustments(UUID user) {
        return jdbc.sql("select count(*) from balance_adjustments where user_id = :u").param("u", user)
                .query(Integer.class).single();
    }

    @Test
    void revisionStartsAtZeroAndBumpsOncePerWrite() {
        UUID user = TestDatabase.newAccount();
        assertThat(revisions.current(user)).isZero();
        tx.executeWithoutResult(s -> write(user, 0, new Body(500, "a"), new AtomicInteger()));
        assertThat(revisions.current(user)).isEqualTo(1);
    }

    @Test
    void staleRevisionIs409AndChangesNothing() {
        UUID user = TestDatabase.newAccount();
        tx.executeWithoutResult(s -> write(user, 0, new Body(500, "a"), new AtomicInteger()));
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> write(user, 0, new Body(700, "stale"), new AtomicInteger())))
                .isInstanceOf(ConflictException.class)
                .extracting(e -> ((ApiException) e).code()).isEqualTo("STALE_REVISION");
        assertThat(adjustments(user)).isEqualTo(1);
        assertThat(revisions.current(user)).isEqualTo(1);
    }

    @Test
    void sameKeySamePayloadReplaysWithoutWritingTwice() {
        UUID user = TestDatabase.newAccount();
        AtomicInteger runs = new AtomicInteger();
        Body body = new Body(1250, "lunch");
        ResponseEntity<String> first = idempotency.execute(user, "key-abc-123", "POST /test", body,
                () -> write(user, 0, body, runs));
        ResponseEntity<String> second = idempotency.execute(user, "key-abc-123", "POST /test", body,
                () -> write(user, 0, body, runs));
        assertThat(runs.get()).isEqualTo(1);
        assertThat(adjustments(user)).isEqualTo(1);
        assertThat(second.getStatusCode().value()).isEqualTo(201);
        assertThat(second.getBody()).isEqualTo(first.getBody());
        assertThat(second.getHeaders().getFirst("Idempotent-Replayed")).isEqualTo("true");
    }

    @Test
    void sameKeyDifferentPayloadIs409() {
        UUID user = TestDatabase.newAccount();
        idempotency.execute(user, "key-def-456", "POST /test", new Body(100, "a"),
                () -> write(user, 0, new Body(100, "a"), new AtomicInteger()));
        assertThatThrownBy(() -> idempotency.execute(user, "key-def-456", "POST /test", new Body(999, "b"),
                () -> write(user, 1, new Body(999, "b"), new AtomicInteger())))
                .extracting(e -> ((ApiException) e).code()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(adjustments(user)).isEqualTo(1);
    }

    @Test
    void failedWriteIsNotRememberedSoRetryWorks() {
        UUID user = TestDatabase.newAccount();
        Body body = new Body(300, "x");
        assertThatThrownBy(() -> idempotency.execute(user, "key-ghi-789", "POST /test", body,
                () -> write(user, 5, body, new AtomicInteger()))).isInstanceOf(ConflictException.class);
        idempotency.execute(user, "key-ghi-789", "POST /test", body, () -> write(user, 0, body, new AtomicInteger()));
        assertThat(adjustments(user)).isEqualTo(1);
    }

    @Test
    void keysAreScopedPerAccount() {
        UUID a = TestDatabase.newAccount();
        UUID b = TestDatabase.newAccount();
        Body body = new Body(100, "x");
        idempotency.execute(a, "shared-key-1", "POST /test", body, () -> write(a, 0, body, new AtomicInteger()));
        AtomicInteger runsB = new AtomicInteger();
        idempotency.execute(b, "shared-key-1", "POST /test", body, () -> write(b, 0, body, runsB));
        assertThat(runsB.get()).isEqualTo(1);
        assertThat(adjustments(a)).isEqualTo(1);
        assertThat(adjustments(b)).isEqualTo(1);
    }

    @Test
    void missingOrBadKeyIs400() {
        UUID user = TestDatabase.newAccount();
        for (String bad : new String[] {null, "", "short", "has spaces in it!"}) {
            assertThatThrownBy(() -> idempotency.execute(user, bad, "POST /test", new Body(1, "x"),
                    () -> write(user, 0, new Body(1, "x"), new AtomicInteger())))
                    .extracting(e -> ((ApiException) e).status()).isEqualTo(400);
        }
        assertThat(adjustments(user)).isZero();
    }

    @Test
    void concurrentRetriesWithSameKeyWriteOnce() throws Exception {
        UUID user = TestDatabase.newAccount();
        Body body = new Body(4050, "textbook");
        AtomicInteger runs = new AtomicInteger();
        Callable<Integer> call = () -> idempotency.execute(user, "key-race-001", "POST /test", body,
                () -> write(user, 0, body, runs)).getStatusCode().value();
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<Integer>> results = pool.invokeAll(List.of(call, call, call, call));
            for (Future<Integer> f : results) {
                assertThat(f.get()).isEqualTo(201);
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(runs.get()).isEqualTo(1);
        assertThat(adjustments(user)).isEqualTo(1);
        assertThat(revisions.current(user)).isEqualTo(1);
    }

    @Test
    void concurrentWritesWithSameRevisionOnlyOneWins() throws Exception {
        UUID user = TestDatabase.newAccount();
        Callable<String> call = () -> {
            try {
                tx.executeWithoutResult(s -> write(user, 0, new Body(100, "race"), new AtomicInteger()));
                return "ok";
            } catch (ConflictException e) {
                return e.code();
            }
        };
        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            List<String> outcomes = pool.invokeAll(List.of(call, call, call)).stream().map(f -> {
                try {
                    return f.get();
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }).toList();
            assertThat(outcomes).containsOnlyOnce("ok");
            assertThat(outcomes.stream().filter("STALE_REVISION"::equals)).hasSize(2);
        } finally {
            pool.shutdownNow();
        }
        assertThat(adjustments(user)).isEqualTo(1);
        assertThat(revisions.current(user)).isEqualTo(1);
    }
}
