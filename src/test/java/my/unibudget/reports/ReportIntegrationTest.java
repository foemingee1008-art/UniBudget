package my.unibudget.reports;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import my.unibudget.account.AccountService;
import my.unibudget.account.BootstrapService;
import my.unibudget.account.OnboardingService;
import my.unibudget.account.ProfileRepository;
import my.unibudget.common.ApiException;
import my.unibudget.config.AppProperties;
import my.unibudget.consistency.RevisionGuard;
import my.unibudget.ledger.LedgerRepository;
import my.unibudget.ledger.LedgerService;
import my.unibudget.ledger.RecordInput;
import my.unibudget.ledger.SummaryService;
import my.unibudget.plans.PlanRepository;
import my.unibudget.plans.PlanService;
import my.unibudget.support.TestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Contract v0.1 §08 against the real test database: summary, reports, forecast, read-only what-if. */
class ReportIntegrationTest {

    static final LocalDate TODAY = LocalDate.of(2026, 12, 3);

    JdbcClient jdbc;
    TransactionTemplate tx;
    ReportService reports;
    LedgerService ledger;
    OnboardingService onboarding;
    RevisionGuard revisions;

    @BeforeEach
    void wire() {
        jdbc = TestDatabase.jdbc();
        tx = TestDatabase.tx();
        Clock clock = Clock.fixed(TODAY.atTime(12, 0).toInstant(ZoneOffset.ofHours(8)), ZoneId.of("Asia/Kuala_Lumpur"));
        ProfileRepository profiles = new ProfileRepository(jdbc, new AppProperties(ZoneId.of("Asia/Kuala_Lumpur"), null, null));
        LedgerRepository ledgerRepo = new LedgerRepository(jdbc);
        PlanRepository planRepo = new PlanRepository(jdbc);
        revisions = new RevisionGuard(jdbc);
        SummaryService summaries = new SummaryService(jdbc, clock);
        ledger = new LedgerService(ledgerRepo, summaries, revisions, profiles, clock);
        PlanService plans = new PlanService(planRepo, summaries, revisions, profiles);
        BootstrapService bootstrap = new BootstrapService(new AccountService(jdbc), profiles, ledgerRepo, ledger, plans,
                summaries, revisions, JsonMapper.builder().build(), new my.unibudget.subscriptions.SubscriptionService(new my.unibudget.subscriptions.SubscriptionRepository(jdbc), summaries, revisions, profiles, clock), new my.unibudget.more.PreferenceService(jdbc));
        onboarding = new OnboardingService(profiles, planRepo, ledgerRepo, revisions, bootstrap,
                JsonMapper.builder().build(), clock);
        reports = new ReportService(summaries, ledgerRepo, planRepo, profiles, revisions, clock);
    }

    <T> T inTx(Supplier<T> s) {
        return tx.execute(st -> s.get());
    }

    UUID onboarded() {
        UUID u = TestDatabase.newAccount();
        inTx(() -> onboarding.complete(u, new OnboardingService.CompleteRequest("D", 85_000L, 100_000L, "Monthly",
                28_000L, 10_000L, "Langkawi", "Short-term", 150_000L, 15_000L, LocalDate.of(2027, 3, 1), List.of(), 0L)));
        return u;
    }

    void spend(UUID u, String name, long sen, String type, LocalDate date) {
        inTx(() -> ledger.create(u, new RecordInput(name, sen, type, "Food & Beverage", "Manual Entry", date, "", null,
                null, revisions.current(u))));
    }

    @Test
    void dashboardSummaryMatchesContractShapeAndAsOf() {
        UUID u = onboarded();
        spend(u, "Lunch", 1_250, "Expense", TODAY);
        spend(u, "Dinner", 2_000, "Expense", TODAY.minusDays(1));
        var today = inTx(() -> reports.dashboardSummary(u, null)).data();
        assertThat(today.balanceSen()).isEqualTo(81_750);
        assertThat(today.plannedSen()).isEqualTo(53_000);
        assertThat(today.flexibleSen()).isEqualTo(28_750);
        assertThat(today.todayExpenseSen()).isEqualTo(1_250);
        assertThat(today.monthExpenseSen()).isEqualTo(3_250);
        var yesterday = inTx(() -> reports.dashboardSummary(u, TODAY.minusDays(1))).data();
        assertThat(yesterday.todayExpenseSen()).isEqualTo(2_000);
        assertThatThrownBy(() -> inTx(() -> reports.dashboardSummary(u, TODAY.plusDays(1))))
                .extracting(e -> ((ApiException) e).status()).isEqualTo(422);
    }

    @Test
    void monthReportWithPreviousMonthComparison() {
        UUID u = onboarded();
        spend(u, "Lunch", 1_500, "Expense", TODAY);
        spend(u, "Refund", 500, "Refund", TODAY);
        spend(u, "Old lunch", 1_000, "Expense", LocalDate.of(2026, 11, 20));
        ReportService.MonthReport r = inTx(() -> reports.month(u, YearMonth.of(2026, 12))).data();
        assertThat(r.totals().grossSen()).isEqualTo(1_500);
        assertThat(r.totals().expensesSen()).isEqualTo(1_000);
        assertThat(r.totals().categories()).extracting(ReportService.CategoryTotal::grossSen).containsExactly(1_500L);
        assertThat(r.previousMonthExpensesSen()).isEqualTo(1_000);
        assertThat(r.expenseChangePercent()).isEqualTo(0.0);
        assertThat(r.weekly()).hasSize(1);
        assertThat(r.weekly().getFirst().endExclusive()).isEqualTo(TODAY.plusDays(1));
    }

    @Test
    void analysisImportIsSourceOnlyAndDuplicateSafe() {
        UUID u = onboarded();
        long rev = revisions.current(u);
        var service = new TngAnalysisService(jdbc, revisions,
                Clock.fixed(TODAY.atStartOfDay(ZoneId.of("Asia/Kuala_Lumpur")).toInstant(), ZoneId.of("Asia/Kuala_Lumpur")));
        LocalDate date = LocalDate.of(2026, 11, 20);
        var rows = List.of(new TngAnalysisService.Row("wallet-v2:a:b:10", date, -1500L, "Expense"),
                new TngAnalysisService.Row("wallet-v2:c:d:10", date, 10000L, "Transfer"),
                new TngAnalysisService.Row("wallet-v2:e:f:10", date, 500L, "Refund"));
        var imported = inTx(() -> service.save(u, new TngAnalysisService.Request(rows, rev)));
        assertThat(imported.data().saved()).isEqualTo(3);
        assertThat(imported.revision()).isEqualTo(rev + 1);
        var duplicate = inTx(() -> service.save(u, new TngAnalysisService.Request(rows, rev + 1)));
        assertThat(duplicate.data().duplicate()).isEqualTo(3);
        assertThat(duplicate.revision()).isEqualTo(rev + 1);
        var report = inTx(() -> reports.month(u, YearMonth.of(2026, 11))).data();
        assertThat(report.totals().expensesSen()).isZero();
        assertThat(report.tngTrend().totals().expensesSen()).isEqualTo(1000);
        assertThat(report.tngTrend().totals().incomeSen()).isZero();
        assertThat(report.tngTrend().totals().inflowSen()).isEqualTo(10500);
        assertThat(report.tngTrend().totals().outflowSen()).isEqualTo(1500);
        assertThat(inTx(() -> reports.dashboardSummary(u, null)).data().balanceSen()).isEqualTo(85000);
        assertThat(jdbc.sql("select count(*) from ledger_records where user_id=:u and source='TNG History Import'").param("u",u).query(Integer.class).single()).isZero();
        // A new row followed by a conflicting duplicate must roll back the whole batch.
        var bad = List.of(new TngAnalysisService.Row("wallet-v2:aa:bb:10", date, -100L, "Expense"),
                new TngAnalysisService.Row("wallet-v2:a:b:10", date, -9999L, "Expense"));
        assertThatThrownBy(() -> inTx(() -> service.save(u, new TngAnalysisService.Request(bad, rev + 1))))
                .isInstanceOf(my.unibudget.common.ConflictException.class);
        assertThat(revisions.current(u)).isEqualTo(rev + 1);
        assertThat(inTx(() -> reports.month(u, YearMonth.of(2026, 11))).data().tngTrend().totals().count()).isEqualTo(3);
        assertThatThrownBy(() -> inTx(() -> service.save(u, new TngAnalysisService.Request(rows, rev))))
                .isInstanceOf(my.unibudget.common.ConflictException.class);
        UUID other = onboarded();
        assertThat(inTx(() -> reports.month(other, YearMonth.of(2026, 11))).data().tngTrend().totals().count()).isZero();
    }

    @Test
    void forecastUsesProfileMonthlyIncomeByDefault() {
        UUID u = onboarded();
        spend(u, "Groceries", 7_000, "Expense", TODAY.minusDays(6));
        ReportService.ForecastView f = inTx(() -> reports.forecast(u, 30, null, null)).data();
        assertThat(f.coverage()).isEqualTo(7);
        assertThat(f.incomeSen()).isEqualTo(100_000);   // monthly income × 30 / 30
        assertThat(f.outflowSen()).isEqualTo(30_000);   // 7,000 × 30 / 7
        assertThat(f.expectedSen()).isEqualTo(78_000 + 100_000 - 30_000);
        assertThatThrownBy(() -> inTx(() -> reports.forecast(u, 14, null, null)))
                .extracting(e -> ((ApiException) e).status()).isEqualTo(422);
    }

    @Test
    void whatIfNeverWritesAnything() {
        UUID u = onboarded();
        long revision = revisions.current(u);
        int rowsBefore = jdbc.sql("select count(*) from ledger_records where user_id = :u").param("u", u)
                .query(Integer.class).single();
        ReportService.ScenarioView s = inTx(() -> reports.whatIf(u, "Spending", 12_000L)).data();
        assertThat(s.afterSen()).isEqualTo(20_000);
        assertThat(s.cashAfterSen()).isEqualTo(73_000);
        ReportService.ScenarioView p = inTx(() -> reports.whatIf(u, "Plans", 5_000L)).data();
        assertThat(p.goals()).hasSize(1);
        assertThat(p.goals().getFirst().allocatedSen()).isEqualTo(5_000);
        assertThat(revisions.current(u)).isEqualTo(revision);
        assertThat(jdbc.sql("select count(*) from ledger_records where user_id = :u").param("u", u)
                .query(Integer.class).single()).isEqualTo(rowsBefore);
        assertThat(jdbc.sql("select reserved_sen from financial_plans where user_id = :u").param("u", u)
                .query(Long.class).single()).isEqualTo(15_000);
    }
}
