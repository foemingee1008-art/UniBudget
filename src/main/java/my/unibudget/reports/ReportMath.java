package my.unibudget.reports;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import my.unibudget.ledger.LedgerRecord;
import my.unibudget.plans.PlanRepository.FinancialPlan;
import my.unibudget.plans.PlanRules;

/**
 * Pure RC6 report maths, ported 1:1 from lib/features/reports/report_logic.dart (PeriodTotals, monthTotals,
 * weeklyTotals, expenseChange, forecast, simulate). Integer sen throughout; Dart's {@code round()} (half away from
 * zero) is reproduced exactly. No I/O.
 */
public final class ReportMath {

    private ReportMath() {
    }

    /** RC6 PeriodTotals over dated, non-history confirmed records. Transfers are excluded from {@code count}. */
    public record PeriodTotals(long grossSen, long refundsSen, long incomeSen, int count,
                               Map<String, Long> categories) {

        public long expensesSen() {
            return grossSen - refundsSen;
        }

        public long cashFlowSen() {
            return incomeSen - expensesSen();
        }

        /** round(cashFlow × 100 / income), or null when income is zero. */
        public Long remainingPercent() {
            return incomeSen == 0 ? null : roundDiv(cashFlowSen() * 100, incomeSen);
        }
    }

    public static PeriodTotals totals(List<LedgerRecord> records) {
        long gross = 0;
        long refunds = 0;
        long income = 0;
        int count = 0;
        Map<String, Long> categories = new LinkedHashMap<>();
        for (LedgerRecord r : records) {
            if (r.history() || r.date() == null || r.amountSen() == null || r.type() == null) {
                continue;
            }
            switch (r.type()) {
                case "Expense" -> {
                    gross += r.amountSen();
                    categories.merge(r.category(), r.amountSen(), Long::sum);
                }
                case "Refund" -> refunds += r.amountSen();
                case "Income" -> income += r.amountSen();
                default -> { }
            }
            if (!"Transfer".equals(r.type())) {
                count++;
            }
        }
        return new PeriodTotals(gross, refunds, income, count, categories);
    }

    /** Records with {@code start <= date < end}. */
    public static List<LedgerRecord> dated(List<LedgerRecord> records, LocalDate start, LocalDate end) {
        return records.stream()
                .filter(r -> !r.history() && r.date() != null && !r.date().isBefore(start) && r.date().isBefore(end))
                .toList();
    }

    /** RC6 monthTotals: the month, cut off after today. */
    public static PeriodTotals monthTotals(List<LedgerRecord> records, LocalDate month, LocalDate today) {
        return totals(dated(records, month.withDayOfMonth(1), monthEnd(month, today)));
    }

    /** RC6 weeklyTotals: 7-day buckets from the 1st, the last one cut at month end or after today. */
    public static List<PeriodTotals> weeklyTotals(List<LedgerRecord> records, LocalDate month, LocalDate today) {
        LocalDate end = monthEnd(month, today);
        List<PeriodTotals> out = new ArrayList<>();
        for (LocalDate start = month.withDayOfMonth(1); start.isBefore(end); start = start.plusDays(7)) {
            LocalDate stop = start.plusDays(7);
            out.add(totals(dated(records, start, stop.isBefore(end) ? stop : end)));
        }
        return out;
    }

    static LocalDate monthEnd(LocalDate month, LocalDate today) {
        LocalDate next = month.withDayOfMonth(1).plusMonths(1);
        LocalDate tomorrow = today.plusDays(1);
        return next.isBefore(tomorrow) ? next : tomorrow;
    }

    /** RC6 expenseChange: % change of net expenses vs the previous period; null when not comparable. */
    public static Double expenseChange(PeriodTotals current, PeriodTotals previous) {
        if (previous.expensesSen() <= 0 || current.count() == 0) {
            return null;
        }
        return (current.expensesSen() - previous.expensesSen()) * 100.0 / previous.expensesSen();
    }

    // ---- forecast ----

    /** RC6 ForecastEstimate. Unavailable (nulls) when income or outflow is unknown: never a fake zero. */
    public record Forecast(int days, int coverage, long balanceSen, Long incomeSen, Long outflowSen) {

        public boolean available() {
            return incomeSen != null && outflowSen != null;
        }

        public Long expectedSen() {
            return available() ? balanceSen + incomeSen - outflowSen : null;
        }

        public Long lowSen() {
            return available() ? balanceSen + incomeSen - roundDiv(outflowSen * 115, 100) : null;
        }

        public Long highSen() {
            return available() ? balanceSen + incomeSen - roundDiv(outflowSen * 85, 100) : null;
        }
    }

    /**
     * RC6 forecast: last 30 calendar days (today-29 .. today) of Expense/Refund; coverage = days since the earliest
     * such record + 1. Automatic outflow needs coverage >= 7 and non-negative net expense.
     */
    public static Forecast forecast(List<LedgerRecord> records, long balanceSen, LocalDate today, int days,
                                    Long expectedIncome, Long expectedOutflow) {
        List<LedgerRecord> rows = dated(records, today.minusDays(29), today.plusDays(1)).stream()
                .filter(r -> "Expense".equals(r.type()) || "Refund".equals(r.type()))
                .sorted(Comparator.comparing(LedgerRecord::date))
                .toList();
        int coverage = rows.isEmpty() ? 0 : (int) ChronoUnit.DAYS.between(rows.getFirst().date(), today) + 1;
        long net = totals(rows).expensesSen();
        Long outflow = expectedOutflow != null ? expectedOutflow
                : coverage >= 7 && net >= 0 ? roundDiv(net * days, coverage) : null;
        return new Forecast(days, coverage, balanceSen, expectedIncome, outflow);
    }

    // ---- what-if ----

    public static final List<String> SCENARIO_MODES = List.of("Spending", "Plans", "Income", "Recurring");

    public record GoalImpact(UUID planId, String name, long allocatedSen, long beforeFundingSen,
                             long afterFundingSen, long additionalGapSen) {
    }

    /** RC6 ScenarioResult. Read-only projection: nothing is written. */
    public record Scenario(String mode, long amountSen, long beforeSen, long afterSen, long cashAfterSen,
                           long plannedAfterSen, long allocatedSen, long unallocatedSen, long futureDeltaSen,
                           long futureEventDeltaSen, List<GoalImpact> goals) {

        public long flexibleAfterEventSen() {
            return afterSen + futureEventDeltaSen;
        }
    }

    /**
     * RC6 simulate. Spending lowers projected cash; Plans fills the funding queue from flexible funds (never more
     * than flexible); Income / Recurring are future events that do not change today's cash.
     */
    public static Scenario simulate(String mode, long amount, long balanceSen, long plannedSen, long flexibleSen,
                                    List<FinancialPlan> plans) {
        if (!SCENARIO_MODES.contains(mode) || amount < 0) {
            throw new IllegalArgumentException("Invalid scenario");
        }
        List<FinancialPlan> queue = PlanRules.queue(plans);
        long budget = "Plans".equals(mode) ? Math.min(amount, Math.max(0, flexibleSen)) : 0;
        long allocated = 0;
        List<Long> adds = new ArrayList<>();
        for (FinancialPlan p : queue) {
            long add = Math.min(PlanRules.remaining(p), budget);
            budget -= add;
            allocated += add;
            adds.add(add);
        }
        long cashDelta = "Spending".equals(mode) ? -amount : 0;
        long after = flexibleSen + cashDelta - allocated;
        long futureDelta = switch (mode) {
            case "Income" -> amount;
            case "Recurring" -> -amount;
            default -> cashDelta;
        };
        long pre = Math.max(0, flexibleSen);
        long post = Math.max(0, after);
        List<GoalImpact> impacts = new ArrayList<>();
        for (int i = 0; i < queue.size(); i++) {
            FinancialPlan p = queue.get(i);
            long gap = PlanRules.remaining(p);
            long add = adds.get(i);
            long beforeFunding = Math.min(gap, pre);
            pre -= beforeFunding;
            long afterFunding = Math.min(gap - add, post);
            post -= afterFunding;
            impacts.add(new GoalImpact(p.id(), p.name(), add, beforeFunding, afterFunding,
                    (gap - add - afterFunding) - (gap - beforeFunding)));
        }
        boolean futureEvent = "Income".equals(mode) || "Recurring".equals(mode);
        return new Scenario(mode, amount, flexibleSen, after, balanceSen + cashDelta, plannedSen + allocated,
                allocated, "Plans".equals(mode) ? amount - allocated : 0, futureDelta,
                futureEvent ? futureDelta : 0, List.copyOf(impacts));
    }

    /** Dart {@code (a / b).round()}: exact division rounded half away from zero. */
    public static long roundDiv(long numerator, long denominator) {
        return new BigDecimal(numerator).divide(new BigDecimal(denominator), 0, RoundingMode.HALF_UP).longValueExact();
    }
}
