package my.unibudget.subscriptions;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Subscriptions and detection seen state (schema v0.1 §06). Every statement is scoped by {@code user_id}. */
@Repository
public class SubscriptionRepository {

    static final String COLUMNS = "id, name, amount_sen, cycle, date, reminder, reserve, active";

    private final JdbcClient jdbc;

    public SubscriptionRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** RC6 TrackedSubscription. */
    public record Subscription(UUID id, String name, long amountSen, String cycle, LocalDate date, boolean reminder,
                               boolean reserve, boolean active) implements SubscriptionRules.Tracked {
    }

    /** A confirmed payment that looks like a subscription and has not been resolved yet. */
    public record Candidate(UUID transactionId, String name, long amountSen, LocalDate date, String category,
                            String reason) {
    }

    public List<Subscription> list(UUID userId) {
        return jdbc.sql("select " + COLUMNS + " from subscriptions where user_id = :u order by created_at, id")
                .param("u", userId).query(SubscriptionRepository::map).list();
    }

    public Optional<Subscription> find(UUID userId, UUID id) {
        return jdbc.sql("select " + COLUMNS + " from subscriptions where user_id = :u and id = :id")
                .param("u", userId).param("id", id).query(SubscriptionRepository::map).optional();
    }

    public Optional<Subscription> findByNameKey(UUID userId, String nameKey) {
        return jdbc.sql("select " + COLUMNS + " from subscriptions where user_id = :u and name_key = :k")
                .param("u", userId).param("k", nameKey).query(SubscriptionRepository::map).optional();
    }

    public Subscription insert(UUID userId, Subscription s) {
        return jdbc.sql("insert into subscriptions (user_id, name, name_key, amount_sen, cycle, date, reminder, reserve,"
                        + " active) values (:u, :name, :key, :amount, :cycle, :date, :reminder, :reserve, :active)"
                        + " returning " + COLUMNS)
                .param("u", userId).param("name", s.name()).param("key", SubscriptionRules.nameKey(s.name()))
                .param("amount", s.amountSen()).param("cycle", s.cycle()).param("date", s.date())
                .param("reminder", s.reminder()).param("reserve", s.reserve()).param("active", s.active())
                .query(SubscriptionRepository::map).single();
    }

    public Subscription update(UUID userId, Subscription s) {
        return jdbc.sql("update subscriptions set name = :name, name_key = :key, amount_sen = :amount, cycle = :cycle,"
                        + " date = :date, reminder = :reminder, reserve = :reserve, active = :active, updated_at = now()"
                        + " where user_id = :u and id = :id returning " + COLUMNS)
                .param("u", userId).param("id", s.id()).param("name", s.name())
                .param("key", SubscriptionRules.nameKey(s.name())).param("amount", s.amountSen())
                .param("cycle", s.cycle()).param("date", s.date()).param("reminder", s.reminder())
                .param("reserve", s.reserve()).param("active", s.active())
                .query(SubscriptionRepository::map).single();
    }

    /**
     * Confirmed, non-history Expense records with no detection decision yet, oldest first. The SQL prefilter is
     * loose (RC6 words at any date, anything in the last 60 days); {@link SubscriptionRules#suggestionReason}
     * makes the exact decision.
     */
    public List<Candidate> unresolvedCandidates(UUID userId, LocalDate today, boolean phaseA) {
        return jdbc.sql("""
                        select r.id, r.name, r.amount_sen, r.date, r.category from ledger_records r
                        where r.user_id = :u and r.status = 'confirmed' and not r.history and r.type = 'Expense'
                          and (r.name ~* '(spotify|netflix|canva|google|icloud|microsoft|subscription|membership)'
                               or r.date >= :since)
                          and not exists (select 1 from subscription_events e
                                          where e.user_id = :u and e.transaction_id = r.id)
                        order by r.created_at, r.id""")
                .param("u", userId).param("since", today.minusDays(SubscriptionRules.NEW_RULE_WINDOW_DAYS))
                .query((rs, n) -> {
                    String name = rs.getString("name");
                    String category = rs.getString("category");
                    LocalDate date = rs.getObject("date", LocalDate.class);
                    return new Candidate(rs.getObject("id", UUID.class), name, rs.getLong("amount_sen"), date,
                            category, SubscriptionRules.suggestionReason(name, category, date, today, phaseA));
                })
                .list().stream().filter(c -> c.reason() != null).toList();
    }

    /** Records a decision for each payment (idempotent per payment). */
    public void markResolved(UUID userId, Collection<UUID> transactionIds, String choice) {
        for (UUID id : transactionIds) {
            jdbc.sql("insert into subscription_events (user_id, transaction_id, choice) values (:u, :t, :c)"
                            + " on conflict (user_id, transaction_id) do nothing")
                    .param("u", userId).param("t", id).param("c", choice).update();
        }
    }

    /** Confirmed non-history Expense payments dated in [from, to], for the renewal-already-recorded check. */
    public List<SubscriptionRules.Payment> expensesBetween(UUID userId, LocalDate from, LocalDate to) {
        return paymentsBetween(jdbc, userId, from, to);
    }

    static List<SubscriptionRules.Payment> paymentsBetween(JdbcClient jdbc, UUID userId, LocalDate from, LocalDate to) {
        return jdbc.sql("""
                        select name, amount_sen, date from ledger_records
                        where user_id = :u and status = 'confirmed' and not history and type = 'Expense'
                          and date >= :from and date <= :to""")
                .param("u", userId).param("from", from).param("to", to)
                .query((rs, n) -> new SubscriptionRules.Payment(rs.getString("name"), rs.getLong("amount_sen"),
                        rs.getObject("date", LocalDate.class)))
                .list();
    }

    /** The global renewal-reminder switch from preferences (RC6 default: on). */
    public boolean renewalReminders(UUID userId) {
        return jdbc.sql("select renewals from user_preferences where user_id = :u").param("u", userId)
                .query(Boolean.class).optional().orElse(true);
    }

    /** Eligible renewal reserves for the summary (planned funds), RC6 rule. */
    public static long reserveSen(JdbcClient jdbc, UUID userId, LocalDate today) {
        return reserveSen(jdbc, userId, today, false);
    }

    /** Eligible renewal reserves; {@code v2} applies the one-exact-payment rule. */
    public static long reserveSen(JdbcClient jdbc, UUID userId, LocalDate today, boolean v2) {
        LocalDate horizon = today.plusDays(SubscriptionRules.RESERVE_WINDOW_DAYS);
        List<Subscription> subs = jdbc.sql("select " + COLUMNS + " from subscriptions where user_id = :u and active"
                        + " and reserve and date >= :today and date <= :horizon")
                .param("u", userId).param("today", today).param("horizon", horizon)
                .query(SubscriptionRepository::map).list();
        if (subs.isEmpty()) {
            return 0;
        }
        return SubscriptionRules.reserveSen(subs, paymentsBetween(jdbc, userId, today, horizon), today, v2);
    }

    static Subscription map(ResultSet rs, int n) throws SQLException {
        return new Subscription(rs.getObject("id", UUID.class), rs.getString("name"), rs.getLong("amount_sen"),
                rs.getString("cycle"), rs.getObject("date", LocalDate.class), rs.getBoolean("reminder"),
                rs.getBoolean("reserve"), rs.getBoolean("active"));
    }
}
