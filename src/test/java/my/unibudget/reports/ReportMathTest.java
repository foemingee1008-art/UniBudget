package my.unibudget.reports;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import my.unibudget.ledger.LedgerRecord;
import my.unibudget.plans.PlanRepository.FinancialPlan;
import org.junit.jupiter.api.Test;

/** RC6 report_logic.dart ported: totals, month/weekly windows, expense change, forecast and what-if. */
class ReportMathTest {

    static final LocalDate TODAY = LocalDate.of(2026, 12, 3);

    static LedgerRecord r(String type, long sen, String category, LocalDate date) {
        return new LedgerRecord(UUID.randomUUID(), "confirmed", "x", sen, "MYR", type, category, "Manual Entry", date,
                "", false, false, null, null, false, null, Instant.now(), Instant.now());
    }

    static LedgerRecord history(long sen, LocalDate date) {
        return new LedgerRecord(UUID.randomUUID(), "confirmed", "old", sen, "MYR", "Expense", "Other",
                "TNG History Import", date, "", true, false, null, null, false, null, Instant.now(), Instant.now());
    }

    @Test
    void totalsAreNetOfRefundsExcludeTransfersFromCountAndIgnoreHistory() {
        ReportMath.PeriodTotals t = ReportMath.totals(List.of(
                r("Expense", 1_250, "Food & Beverage", TODAY),
                r("Expense", 800, "Transport", TODAY),
                r("Refund", 500, "Shopping", TODAY),
                r("Income", 100_000, "Allowance", TODAY),
                r("Transfer", 1_000, "Other", TODAY),
                history(9_999, TODAY)));
        assertThat(t.grossSen()).isEqualTo(2_050);
        assertThat(t.expensesSen()).isEqualTo(1_550);
        assertThat(t.incomeSen()).isEqualTo(100_000);
        assertThat(t.cashFlowSen()).isEqualTo(98_450);
        assertThat(t.count()).isEqualTo(4);   // transfer and history excluded
        assertThat(t.categories()).containsEntry("Food & Beverage", 1_250L).containsEntry("Transport", 800L)
                .doesNotContainKey("Shopping");   // categories are gross EXPENSE only
        assertThat(t.remainingPercent()).isEqualTo(98L);   // round(98,450 × 100 / 100,000) = round(98.45)
    }

    @Test
    void remainingPercentIsNullWithoutIncomeAndRoundsHalfAwayFromZero() {
        assertThat(ReportMath.totals(List.of(r("Expense", 100, "Other", TODAY))).remainingPercent()).isNull();
        assertThat(ReportMath.roundDiv(-5, 10)).isEqualTo(-1);   // Dart (-0.5).round() == -1
        assertThat(ReportMath.roundDiv(5, 10)).isEqualTo(1);
        assertThat(ReportMath.roundDiv(-4, 10)).isZero();
    }

    @Test
    void currentMonthStopsAfterTodayAndWeeksAreSevenDayBuckets() {
        List<LedgerRecord> rows = List.of(
                r("Expense", 100, "Other", LocalDate.of(2026, 12, 1)),
                r("Expense", 200, "Other", LocalDate.of(2026, 12, 3)),
                r("Expense", 400, "Other", LocalDate.of(2026, 12, 4)),     // after today: excluded
                r("Expense", 800, "Other", LocalDate.of(2026, 11, 30)));   // previous month
        assertThat(ReportMath.monthTotals(rows, TODAY, TODAY).grossSen()).isEqualTo(300);
        assertThat(ReportMath.weeklyTotals(rows, TODAY, TODAY)).hasSize(1);   // Dec 1..3 only
        List<ReportMath.PeriodTotals> nov = ReportMath.weeklyTotals(rows, LocalDate.of(2026, 11, 1), TODAY);
        assertThat(nov).hasSize(5);   // 1-7, 8-14, 15-21, 22-28, 29-30
        assertThat(nov.getLast().grossSen()).isEqualTo(800);
    }

    @Test
    void expenseChangeNeedsComparableHistory() {
        ReportMath.PeriodTotals prev = ReportMath.totals(List.of(r("Expense", 1_000, "Other", TODAY)));
        ReportMath.PeriodTotals cur = ReportMath.totals(List.of(r("Expense", 1_500, "Other", TODAY)));
        assertThat(ReportMath.expenseChange(cur, prev)).isEqualTo(50.0);
        assertThat(ReportMath.expenseChange(cur, ReportMath.totals(List.of()))).isNull();
        assertThat(ReportMath.expenseChange(ReportMath.totals(List.of()), prev)).isNull();
    }

    @Test
    void forecastIsUnavailableWithLessThanSevenDaysOfHistory() {
        ReportMath.Forecast f = ReportMath.forecast(List.of(r("Expense", 1_000, "Other", TODAY.minusDays(3))),
                85_000, TODAY, 30, 100_000L, null);
        assertThat(f.coverage()).isEqualTo(4);
        assertThat(f.available()).isFalse();
        assertThat(f.expectedSen()).isNull();
    }

    @Test
    void forecastProjectsOutflowAndRange() {
        // 7 days of history (coverage 7): net 7,000 → outflow 7,000 × 30 / 7 = 30,000
        ReportMath.Forecast f = ReportMath.forecast(List.of(
                r("Expense", 7_500, "Other", TODAY.minusDays(6)),
                r("Refund", 500, "Other", TODAY)), 85_000, TODAY, 30, 100_000L, null);
        assertThat(f.coverage()).isEqualTo(7);
        assertThat(f.outflowSen()).isEqualTo(30_000);
        assertThat(f.expectedSen()).isEqualTo(155_000);
        assertThat(f.lowSen()).isEqualTo(150_500);    // outflow × 115%
        assertThat(f.highSen()).isEqualTo(159_500);   // outflow × 85%
        // a manual outflow wins
        assertThat(ReportMath.forecast(List.of(), 85_000, TODAY, 7, 0L, 2_000L).expectedSen()).isEqualTo(83_000);
    }

    static FinancialPlan plan(String id, long target, long reserved, LocalDate date, boolean pinned) {
        return new FinancialPlan(UUID.fromString(id), "Plan " + id.charAt(0), "Short-term", target, 0, reserved, date,
                pinned, pinned ? 1 : 0, false);
    }

    @Test
    void spendingWhatIfVectorFromSupplement09() {
        ReportMath.Scenario s = ReportMath.simulate("Spending", 12_000, 85_000, 53_000, 32_000, List.of());
        assertThat(s.beforeSen()).isEqualTo(32_000);
        assertThat(s.afterSen()).isEqualTo(20_000);
        assertThat(s.cashAfterSen()).isEqualTo(73_000);
        assertThat(s.plannedAfterSen()).isEqualTo(53_000);
        assertThat(s.futureEventDeltaSen()).isZero();
    }

    @Test
    void plansWhatIfFillsTheQueueOnlyFromFlexibleFunds() {
        FinancialPlan lead = plan("a0000000-0000-0000-0000-000000000000", 20_000, 15_000, LocalDate.of(2027, 1, 1), true);
        FinancialPlan next = plan("b0000000-0000-0000-0000-000000000000", 50_000, 0, LocalDate.of(2027, 2, 1), false);
        ReportMath.Scenario s = ReportMath.simulate("Plans", 40_000, 85_000, 53_000, 32_000, List.of(lead, next));
        assertThat(s.allocatedSen()).isEqualTo(32_000);     // capped by flexible
        assertThat(s.unallocatedSen()).isEqualTo(8_000);
        assertThat(s.afterSen()).isZero();
        assertThat(s.cashAfterSen()).isEqualTo(85_000);     // plans never move cash
        assertThat(s.goals()).extracting(ReportMath.GoalImpact::allocatedSen).containsExactly(5_000L, 27_000L);
    }

    @Test
    void incomeAndRecurringAreFutureEventsOnly() {
        ReportMath.Scenario inc = ReportMath.simulate("Income", 10_000, 85_000, 53_000, 32_000, List.of());
        assertThat(inc.afterSen()).isEqualTo(32_000);
        assertThat(inc.flexibleAfterEventSen()).isEqualTo(42_000);
        ReportMath.Scenario rec = ReportMath.simulate("Recurring", 1_590, 85_000, 53_000, 32_000, List.of());
        assertThat(rec.cashAfterSen()).isEqualTo(85_000);
        assertThat(rec.flexibleAfterEventSen()).isEqualTo(30_410);
    }

    @Test
    void negativeFlexibleStaysNegativeAndInvalidModesAreRejected() {
        ReportMath.Scenario s = ReportMath.simulate("Spending", 5_000, 1_000, 3_000, -2_000, List.of());
        assertThat(s.afterSen()).isEqualTo(-7_000);
        assertThatThrownBy(() -> ReportMath.simulate("Gamble", 1, 0, 0, 0, List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ReportMath.simulate("Spending", -1, 0, 0, 0, List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
