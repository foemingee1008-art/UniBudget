package my.unibudget.ledger;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import my.unibudget.config.FinancialModel;
import my.unibudget.subscriptions.SubscriptionRules;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The single place that decides which allocation each confirmed transaction uses (docs/FINANCIAL_MODEL_V2.md §1,
 * §3, §11.1, §11.3, §11.4). Computed on read from persisted state, inside the caller's transaction; nothing is
 * stored, so edits, deletions, retries and replays cannot double-count.
 *
 * <p>Precedence: a payment that settles a subscription renewal never consumes the essential budget; otherwise an
 * ESSENTIAL Expense or Refund inside the current essential window consumes or returns budget; everything else is
 * flexible. Every transaction affects cash exactly once, through the balance, and at most one allocation.
 */
public class Allocations {

    public static final String ESSENTIAL = "ESSENTIAL";
    public static final String FLEXIBLE = "FLEXIBLE";
    public static final String SUBSCRIPTION = "SUBSCRIPTION";
    public static final String OUTSIDE_PERIOD = "OUTSIDE_PERIOD";
    public static final String PENDING = "PENDING";
    public static final String HISTORY = "HISTORY";
    public static final String INCOME = "INCOME";
    public static final String TRANSFER = "TRANSFER";

    public static final String REMAINING = "REMAINING";
    public static final String FULL_PERIOD = "FULL_PERIOD";

    private final JdbcClient jdbc;
    private final Clock clock;
    private final FinancialModel model;

    public Allocations(JdbcClient jdbc, Clock clock, FinancialModel model) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.model = model;
    }

    /**
     * The essential budget for the current month. {@code calculation} is DYNAMIC under financial model v2 and
     * STATIC otherwise (then nothing is consumed: used 0, remaining = the stored amount, as the v1 formula does).
     *
     * @param status CONFIRMED, or NEEDS_CONFIRMATION when a new month started and the user has not confirmed it
     */
    public record EssentialView(String calculation, LocalDate periodStart, LocalDate periodEnd, LocalDate windowFrom,
                                String basisKind, Long monthlyBudgetSen, long periodBudgetSen, long usedSen,
                                long remainingSen, String status, String provisionalSource,
                                Boolean previousAmountWasPartial) {
    }

    /** One consistent view of the allocations, used by the summary, records, what-if and the copilot. */
    public record Snapshot(EssentialView essential, Set<UUID> essentialIds, Set<UUID> settlingIds, boolean v2) {

        /** The essential amount inside planned funds. */
        public long essentialPlannedSen() {
            return essential.remainingSen();
        }

        /** The allocation this record uses: the {@code fundingEffect} shown to the app. */
        public String effect(LedgerRecord r) {
            String fixed = contextFree(r);
            if (fixed != null) {
                return fixed;
            }
            if (settlingIds.contains(r.id())) {
                return SUBSCRIPTION;
            }
            if (!v2) {
                return FLEXIBLE;
            }
            if (ESSENTIAL.equals(r.fundingSource())) {
                return essentialIds.contains(r.id()) ? ESSENTIAL : OUTSIDE_PERIOD;
            }
            return FLEXIBLE;
        }

        public LedgerRecord withEffect(LedgerRecord r) {
            return r.withEffect(effect(r));
        }

        public List<LedgerRecord> withEffects(List<LedgerRecord> records) {
            return records.stream().map(this::withEffect).toList();
        }
    }

    /** Effects that need no context: drafts, history, income and transfers. Null for Expense and Refund. */
    public static String contextFree(LedgerRecord r) {
        if (r.isDraft() || r.type() == null) {
            return PENDING;
        }
        if (r.history()) {
            return HISTORY;
        }
        return switch (r.type()) {
            case "Income" -> INCOME;
            case "Transfer" -> TRANSFER;
            default -> null;
        };
    }

    public Snapshot snapshot(UUID userId) {
        return snapshot(userId, LocalDate.now(clock));
    }

    public Snapshot snapshot(UUID userId, LocalDate today) {
        Set<UUID> settling = settlingPayments(userId);
        Profile p = profile(userId);
        LocalDate monthStart = today.withDayOfMonth(1);
        LocalDate monthEnd = monthStart.plusMonths(1).minusDays(1);
        if (!model.v2()) {
            EssentialView view = new EssentialView("STATIC", monthStart, monthEnd, monthStart, p.basisKind(),
                    p.monthlySen(), p.essentialSen(), 0, p.essentialSen(), "CONFIRMED", null, null);
            return new Snapshot(view, Set.of(), settling, false);
        }

        boolean confirmed = p.periodStart() == null || p.periodStart().equals(monthStart);
        long budget;
        String kind;
        Instant basisAt;
        String provisionalSource = null;
        Boolean partial = null;
        if (confirmed) {
            budget = p.essentialSen();
            kind = p.periodStart() == null || p.basisAt() == null ? FULL_PERIOD
                    : p.basisKind() == null ? REMAINING : p.basisKind();
            basisAt = p.basisAt();
        } else {
            // A new month the user has not confirmed: keep money reserved (the conservative choice) and say so.
            budget = p.monthlySen() != null ? p.monthlySen() : p.essentialSen();
            provisionalSource = p.monthlySen() != null ? "MONTHLY_BUDGET" : "PREVIOUS_PERIOD_AMOUNT";
            partial = REMAINING.equals(p.basisKind()) && p.basisAt() != null
                    && localDate(p.basisAt()).isAfter(p.periodStart());
            kind = FULL_PERIOD;
            basisAt = null;
        }
        LocalDate basisDate = basisAt == null ? monthStart : localDate(basisAt);
        LocalDate windowFrom = FULL_PERIOD.equals(kind) || basisDate.isBefore(monthStart) ? monthStart : basisDate;

        long spent = 0;
        long refunded = 0;
        Set<UUID> eligible = new HashSet<>();
        for (EssentialRecord r : essentialRecords(userId, monthStart, monthEnd)) {
            if (settling.contains(r.id()) || !inWindow(r, kind, basisAt, basisDate)) {
                continue;
            }
            eligible.add(r.id());
            if ("Expense".equals(r.type())) {
                spent = Math.addExact(spent, r.amountSen());
            } else {
                refunded = Math.addExact(refunded, r.amountSen());
            }
        }
        // Refunds offset overspending first: used never goes below 0 and remaining never above the budget.
        long used = Math.max(0, spent - refunded);
        long remaining = Math.max(0, budget - used);
        EssentialView view = new EssentialView("DYNAMIC", monthStart, monthEnd, windowFrom, kind, p.monthlySen(),
                budget, used, remaining, confirmed ? "CONFIRMED" : "NEEDS_CONFIRMATION", provisionalSource, partial);
        return new Snapshot(view, Set.copyOf(eligible), settling, true);
    }

    /**
     * REMAINING: the amount was "still due" from {@code basisAt}, so a record dated after that day counts, a
     * record dated that same day counts only if it was created at or after the boundary, and an earlier record
     * does not. FULL_PERIOD: every record of the month counts.
     */
    static boolean inWindow(EssentialRecord r, String kind, Instant basisAt, LocalDate basisDate) {
        if (FULL_PERIOD.equals(kind) || basisAt == null) {
            return true;
        }
        if (r.date().isAfter(basisDate)) {
            return true;
        }
        return r.date().equals(basisDate) && !r.createdAt().isBefore(basisAt);
    }

    private LocalDate localDate(Instant instant) {
        return instant.atZone(clock.getZone()).toLocalDate();
    }

    record Profile(long essentialSen, Instant basisAt, String basisKind, LocalDate periodStart, Long monthlySen) {
    }

    record EssentialRecord(UUID id, String type, long amountSen, LocalDate date, Instant createdAt) {
    }

    private Profile profile(UUID userId) {
        return jdbc.sql("""
                        select essential_sen, essential_basis_at, essential_basis_kind, essential_period_start,
                               essential_monthly_sen
                        from financial_profiles where user_id = :u""")
                .param("u", userId)
                .query((rs, n) -> {
                    OffsetDateTime at = rs.getObject("essential_basis_at", OffsetDateTime.class);
                    long monthly = rs.getLong("essential_monthly_sen");
                    Long monthlySen = rs.wasNull() ? null : monthly;
                    return new Profile(rs.getLong("essential_sen"), at == null ? null : at.toInstant(),
                            rs.getString("essential_basis_kind"), rs.getObject("essential_period_start", LocalDate.class),
                            monthlySen);
                })
                .optional().orElse(new Profile(0, null, null, null, null));
    }

    private List<EssentialRecord> essentialRecords(UUID userId, LocalDate from, LocalDate to) {
        return jdbc.sql("""
                        select id, type, amount_sen, date, created_at from ledger_records
                        where user_id = :u and status = 'confirmed' and not history and funding_source = 'ESSENTIAL'
                          and type in ('Expense', 'Refund') and date >= :from and date <= :to""")
                .param("u", userId).param("from", from).param("to", to)
                .query((rs, n) -> new EssentialRecord(rs.getObject("id", UUID.class), rs.getString("type"),
                        rs.getLong("amount_sen"), rs.getObject("date", LocalDate.class),
                        rs.getObject("created_at", OffsetDateTime.class).toInstant()))
                .list();
    }

    record ReservedSubscription(String name, long amountSen, LocalDate date) implements SubscriptionRules.Tracked {
        @Override
        public String cycle() {
            return "Unknown";
        }

        @Override
        public boolean reminder() {
            return false;
        }

        @Override
        public boolean reserve() {
            return true;
        }

        @Override
        public boolean active() {
            return true;
        }
    }

    /**
     * Payments that settle a reserved subscription renewal by the legacy exact match (same name key, amount and
     * date). Under v2 only a <b>unique</b> exact payment settles; with two or more, none does and the renewal
     * needs an explicit choice. Under v1 any exact payment settles, as RC6 does.
     */
    private Set<UUID> settlingPayments(UUID userId) {
        List<ReservedSubscription> subs = jdbc.sql("""
                        select name, amount_sen, date from subscriptions
                        where user_id = :u and active and reserve and date is not null""")
                .param("u", userId)
                .query((rs, n) -> new ReservedSubscription(rs.getString("name"), rs.getLong("amount_sen"),
                        rs.getObject("date", LocalDate.class)))
                .list();
        if (subs.isEmpty()) {
            return Set.of();
        }
        List<LocalDate> dates = subs.stream().map(ReservedSubscription::date).distinct().toList();
        record Payment(UUID id, String name, long amountSen, LocalDate date) {
        }
        List<Payment> payments = jdbc.sql("""
                        select id, name, amount_sen, date from ledger_records
                        where user_id = :u and status = 'confirmed' and not history and type = 'Expense'
                          and date in (:dates)""")
                .param("u", userId).param("dates", dates)
                .query((rs, n) -> new Payment(rs.getObject("id", UUID.class), rs.getString("name"),
                        rs.getLong("amount_sen"), rs.getObject("date", LocalDate.class)))
                .list();
        Map<ReservedSubscription, List<UUID>> matches = new HashMap<>();
        for (ReservedSubscription s : subs) {
            List<UUID> ids = new ArrayList<>();
            for (Payment p : payments) {
                if (SubscriptionRules.isExactPayment(s, p.name(), p.amountSen(), p.date())) {
                    ids.add(p.id());
                }
            }
            matches.put(s, ids);
        }
        Set<UUID> settling = new HashSet<>();
        for (List<UUID> ids : matches.values()) {
            if (model.v2() ? ids.size() == 1 : !ids.isEmpty()) {
                settling.addAll(ids);
            }
        }
        return Set.copyOf(settling);
    }
}
