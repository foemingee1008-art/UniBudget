package my.unibudget.reports;

import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import my.unibudget.account.ProfileRepository;
import my.unibudget.api.ApiResponse;
import my.unibudget.common.ValidationException;
import my.unibudget.consistency.RevisionGuard;
import my.unibudget.ledger.LedgerRecord;
import my.unibudget.ledger.LedgerRepository;
import my.unibudget.ledger.SummaryService;
import my.unibudget.ledger.SummaryService.Summary;
import my.unibudget.ledger.Vocabulary;
import my.unibudget.plans.PlanRepository;
import my.unibudget.reports.ReportMath.Forecast;
import my.unibudget.reports.ReportMath.PeriodTotals;
import my.unibudget.reports.ReportMath.Scenario;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Dashboard summary, monthly reports, forecast and what-if (contract v0.1 §08). Every method is READ-ONLY (the
 * database transaction itself is read-only) and reads one consistent snapshot with its revision.
 */
@Service
public class ReportService {

    private final SummaryService summaries;
    private final LedgerRepository ledger;
    private final PlanRepository plans;
    private final ProfileRepository profiles;
    private final RevisionGuard revisions;
    private final Clock clock;

    public ReportService(SummaryService summaries, LedgerRepository ledger, PlanRepository plans,
                         ProfileRepository profiles, RevisionGuard revisions, Clock clock) {
        this.summaries = summaries;
        this.ledger = ledger;
        this.plans = plans;
        this.profiles = profiles;
        this.revisions = revisions;
        this.clock = clock;
    }

    public record CategoryTotal(String category, long grossSen) {
    }

    public record Totals(long grossSen, long refundsSen, long expensesSen, long incomeSen, long cashFlowSen,
                         int count, Long remainingPercent, List<CategoryTotal> categories) {

        static Totals of(PeriodTotals t) {
            List<CategoryTotal> cats = new ArrayList<>();
            for (Map.Entry<String, Long> e : t.categories().entrySet()) {
                cats.add(new CategoryTotal(e.getKey(), e.getValue()));
            }
            cats.sort(Comparator.comparingLong(CategoryTotal::grossSen).reversed()
                    .thenComparing(CategoryTotal::category));
            return new Totals(t.grossSen(), t.refundsSen(), t.expensesSen(), t.incomeSen(), t.cashFlowSen(),
                    t.count(), t.remainingPercent(), cats);
        }
    }

    /** One 7-day bucket; {@code endExclusive} is the day after its last day. */
    public record Week(LocalDate start, LocalDate endExclusive, Totals totals) {
    }

    public record MonthReport(String month, Totals totals, List<Week> weekly, long previousMonthExpensesSen,
                              Double expenseChangePercent, TngTrend tngTrend) {
    }

    public record ForecastView(int days, int coverage, boolean available, long balanceSen, Long incomeSen,
                               Long outflowSen, Long expectedSen, Long lowSen, Long highSen) {
    }

    public record ScenarioView(String mode, long amountSen, long beforeSen, long afterSen, long cashAfterSen,
                               long plannedAfterSen, long allocatedSen, long unallocatedSen, long futureDeltaSen,
                               long futureEventDeltaSen, long flexibleAfterEventSen,
                               List<ReportMath.GoalImpact> goals) {
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ApiResponse<Summary> dashboardSummary(UUID userId, LocalDate asOf) {
        LocalDate today = LocalDate.now(clock);
        LocalDate day = asOf == null ? today : asOf;
        if (day.isAfter(today)) {
            throw new ValidationException(Map.of("asOf", "asOf cannot be in the future."));
        }
        return ApiResponse.of(summaries.summary(userId, day), revisions.current(userId));
    }

    /** GET /reports?month=YYYY-MM (default: current month). The current month stops after today. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ApiResponse<MonthReport> month(UUID userId, YearMonth month) {
        LocalDate today = LocalDate.now(clock);
        YearMonth m = month == null ? YearMonth.from(today) : month;
        LocalDate start = m.atDay(1);
        LocalDate previousStart = m.minusMonths(1).atDay(1);
        List<LedgerRecord> rows = ledger.confirmedDated(userId, previousStart, m.plusMonths(1).atDay(1));
        PeriodTotals current = ReportMath.monthTotals(rows, start, today);
        PeriodTotals previous = ReportMath.monthTotals(rows, previousStart, today);
        List<Week> weeks = new ArrayList<>();
        LocalDate end = ReportMath.monthEnd(start, today);
        List<PeriodTotals> weekly = ReportMath.weeklyTotals(rows, start, today);
        LocalDate weekStart = start;
        for (PeriodTotals w : weekly) {
            LocalDate stop = weekStart.plusDays(7).isBefore(end) ? weekStart.plusDays(7) : end;
            weeks.add(new Week(weekStart, stop, Totals.of(w)));
            weekStart = weekStart.plusDays(7);
        }
        return ApiResponse.of(new MonthReport(m.toString(), Totals.of(current), weeks, previous.expensesSen(),
                ReportMath.expenseChange(current, previous), TngTrend.of(ledger.tngAnalysis(userId, start, end), start, end)), revisions.current(userId));
    }

    /**
     * POST /reports/forecast. When {@code expectedIncomeSen} is omitted, RC6's default is used: the profile's
     * monthly income × days / 30 (rounded).
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ApiResponse<ForecastView> forecast(UUID userId, Integer days, Long expectedIncomeSen, Long expectedOutflowSen) {
        new ValidationException.Collector()
                .check(days != null && (days == 7 || days == 30 || days == 90), "days", "Use 7, 30 or 90.")
                .check(expectedIncomeSen == null || (expectedIncomeSen >= 0 && expectedIncomeSen <= Vocabulary.MAX_ONBOARDING_SEN),
                        "expectedIncomeSen", "Must be 0 or more.")
                .check(expectedOutflowSen == null || (expectedOutflowSen >= 0 && expectedOutflowSen <= Vocabulary.MAX_ONBOARDING_SEN),
                        "expectedOutflowSen", "Must be 0 or more.")
                .throwIfAny();
        LocalDate today = LocalDate.now(clock);
        Long income = expectedIncomeSen != null ? expectedIncomeSen
                : ReportMath.roundDiv(profiles.profile(userId).monthlyIncomeSen() * days, 30);
        List<LedgerRecord> rows = ledger.confirmedDated(userId, today.minusDays(29), today.plusDays(1));
        Forecast f = ReportMath.forecast(rows, summaries.balance(userId), today, days, income, expectedOutflowSen);
        return ApiResponse.of(new ForecastView(f.days(), f.coverage(), f.available(), f.balanceSen(), f.incomeSen(),
                f.outflowSen(), f.expectedSen(), f.lowSen(), f.highSen()), revisions.current(userId));
    }

    /** POST /what-if: Spending | Plans | Income | Recurring. A projection only: never writes anything. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ApiResponse<ScenarioView> whatIf(UUID userId, String mode, Long amountSen) {
        new ValidationException.Collector()
                .check(mode != null && ReportMath.SCENARIO_MODES.contains(mode), "mode",
                        "Use one of " + ReportMath.SCENARIO_MODES + ".")
                .check(amountSen != null && amountSen >= 0 && amountSen <= Vocabulary.MAX_ONBOARDING_SEN, "amountSen",
                        "Enter an amount of 0 sen or more.")
                .throwIfAny();
        Summary s = summaries.summary(userId);
        Scenario r = ReportMath.simulate(mode, amountSen, s.balanceSen(), s.plannedSen(), s.flexibleSen(),
                plans.list(userId));
        return ApiResponse.of(new ScenarioView(r.mode(), r.amountSen(), r.beforeSen(), r.afterSen(), r.cashAfterSen(),
                r.plannedAfterSen(), r.allocatedSen(), r.unallocatedSen(), r.futureDeltaSen(), r.futureEventDeltaSen(),
                r.flexibleAfterEventSen(), r.goals()), revisions.current(userId));
    }
}
