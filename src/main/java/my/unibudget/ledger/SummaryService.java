package my.unibudget.ledger;

import java.time.Clock;
import java.time.LocalDate;
import java.util.UUID;
import my.unibudget.subscriptions.SubscriptionRepository;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * The one authoritative financial summary (contract v0.1 §06 and §08, schema §08). Computed in SQL from
 * persisted state; never stored. Must be called inside the same transaction as the reads/writes it reports on.
 *
 * <pre>
 * balance  = opening + SUM(confirmed cashDelta) - openingDelta + SUM(adjustments)
 * planned  = essentials + reserve + baseGoal + SUM(plan.reserved) + eligible subscription renewal reserves
 * flexible = balance - planned            (negative allowed)
 * today / month expense = net expense (Expense - Refund) of dated, confirmed, non-history records
 * month income = Income of dated, confirmed, non-history records in the current month
 * </pre>
 */
@Service
public class SummaryService {

    private final JdbcClient jdbc;
    private final Clock clock;

    public SummaryService(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** Contract §08 summary fields; {@code revision} is also returned in the envelope. */
    public record Summary(long balanceSen, long plannedSen, long flexibleSen, long todayExpenseSen,
                          long monthExpenseSen, long monthIncomeSen, int draftCount) {
    }

    public Summary summary(UUID userId) {
        return summary(userId, LocalDate.now(clock));
    }

    /** Summary with today/month figures computed for {@code today} (the contract's optional {@code asOf}). */
    public Summary summary(UUID userId, LocalDate today) {
        LocalDate monthStart = today.withDayOfMonth(1);
        long subscriptionReserve = SubscriptionRepository.reserveSen(jdbc, userId, today);
        return jdbc.sql("""
                with p as (
                    select coalesce(opening_sen, 0) as opening, opening_delta_sen, essential_sen, reserve_sen, base_goal_sen
                    from financial_profiles where user_id = :u
                ), c as (
                    select * from ledger_records where user_id = :u and status = 'confirmed'
                )
                select
                    p.opening
                    + coalesce((select sum(case when history then 0
                                               when type = 'Expense' then -amount_sen
                                               when type in ('Income', 'Refund') then amount_sen
                                               else 0 end) from c), 0)
                    - p.opening_delta_sen
                    + coalesce((select sum(delta_sen) from balance_adjustments where user_id = :u), 0) as balance,
                    p.essential_sen + p.reserve_sen + p.base_goal_sen
                    + coalesce((select sum(reserved_sen) from financial_plans where user_id = :u), 0) as planned,
                    coalesce((select sum(case type when 'Expense' then amount_sen when 'Refund' then -amount_sen else 0 end)
                              from c where not history and date = :today), 0) as today_expense,
                    coalesce((select sum(case type when 'Expense' then amount_sen when 'Refund' then -amount_sen else 0 end)
                              from c where not history and date >= :monthStart and date <= :today), 0) as month_expense,
                    coalesce((select sum(amount_sen) from c
                              where not history and type = 'Income' and date >= :monthStart and date <= :today), 0) as month_income,
                    (select count(*) from ledger_records where user_id = :u and status = 'draft') as draft_count
                from p""")
                .param("u", userId).param("today", today).param("monthStart", monthStart)
                .query((rs, n) -> {
                    long balance = rs.getLong("balance");
                    long planned = Math.addExact(rs.getLong("planned"), subscriptionReserve);
                    return new Summary(balance, planned, Math.subtractExact(balance, planned),
                            rs.getLong("today_expense"), rs.getLong("month_expense"), rs.getLong("month_income"),
                            rs.getInt("draft_count"));
                })
                .single();
    }

    /** Current balance only (used by balance corrections and deletion previews). */
    public long balance(UUID userId) {
        return summary(userId).balanceSen();
    }
}
