package my.unibudget.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import my.unibudget.account.AccountService;
import my.unibudget.account.BootstrapService;
import my.unibudget.account.OnboardingService;
import my.unibudget.account.ProfileRepository;
import my.unibudget.account.ProfileService;
import my.unibudget.common.ConflictException;
import my.unibudget.common.ValidationException;
import my.unibudget.config.AppProperties;
import my.unibudget.config.FinancialModel;
import my.unibudget.consistency.RevisionGuard;
import my.unibudget.plans.PlanRepository;
import my.unibudget.plans.PlanService;
import my.unibudget.reports.ReportService;
import my.unibudget.subscriptions.SubscriptionRepository;
import my.unibudget.subscriptions.SubscriptionService;
import my.unibudget.subscriptions.SubscriptionService.SubscriptionInput;
import my.unibudget.support.TestDatabase;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Financial model v2, rollout step 2, against a real database: the essential budget is consumed by eligible
 * ESSENTIAL records only, the boundary is a timestamp, refunds offset overspending first, a subscription payment
 * never consumes essentials, and fields mode keeps the v1 numbers.
 *
 * <p>The boundary and {@code created_at} come from the database clock, so this test runs on today's real date in
 * Malaysia rather than a fixed date.
 */
class FinancialModelStep2IntegrationTest {

    static final ZoneId MYT = ZoneId.of("Asia/Kuala_Lumpur");
    static final LocalDate TODAY = LocalDate.now(MYT);
    static final LocalDate MONTH_START = TODAY.withDayOfMonth(1);

    JdbcClient jdbc;
    TransactionTemplate tx;
    RevisionGuard revisions;
    SummaryService summaries;
    LedgerService ledger;
    ProfileService profileService;
    SubscriptionService subs;
    OnboardingService onboarding;
    ReportService reports;

    void wire(FinancialModel.Mode mode) {
        jdbc = TestDatabase.jdbc();
        tx = TestDatabase.tx();
        Clock clock = Clock.system(MYT);
        ProfileRepository profiles = new ProfileRepository(jdbc, new AppProperties(MYT, null, null));
        LedgerRepository ledgerRepo = new LedgerRepository(jdbc);
        revisions = new RevisionGuard(jdbc);
        summaries = new SummaryService(jdbc, clock, FinancialModel.of(mode));
        PlanRepository planRepo = new PlanRepository(jdbc);
        PlanService plans = new PlanService(planRepo, summaries, revisions, profiles);
        ledger = new LedgerService(ledgerRepo, summaries, revisions, profiles, clock);
        subs = new SubscriptionService(new SubscriptionRepository(jdbc), summaries, revisions, profiles, clock,
                FinancialModel.of(mode));
        AccountService accounts = new AccountService(jdbc);
        profileService = new ProfileService(profiles, revisions, summaries, accounts, clock);
        BootstrapService bootstrap = new BootstrapService(accounts, profiles, ledgerRepo, ledger, plans, summaries,
                revisions, JsonMapper.builder().build(), subs, new my.unibudget.more.PreferenceService(jdbc));
        onboarding = new OnboardingService(profiles, planRepo, ledgerRepo, revisions, bootstrap,
                JsonMapper.builder().build(), clock);
        reports = new ReportService(summaries, ledgerRepo, planRepo, profiles, revisions, clock);
    }

    <T> T inTx(Supplier<T> s) {
        return tx.execute(st -> s.get());
    }

    long rev(UUID u) {
        return revisions.current(u);
    }

    /** Balance RM850, essentials RM280 still due from now, emergency reserve RM100, no goal. */
    UUID onboarded() {
        UUID u = TestDatabase.newAccount();
        inTx(() -> onboarding.complete(u, new OnboardingService.CompleteRequest("D", 85_000L, 0L, null, 28_000L,
                10_000L, null, null, null, null, null, List.of(), 0L)));
        return u;
    }

    LedgerService.RecordResult spend(UUID u, String name, long sen, String type, String source, LocalDate date) {
        return inTx(() -> ledger.create(u, new RecordInput(name, sen, type, "Daily Essentials", "Manual Entry", date,
                "", null, null, rev(u), source))).data();
    }

    LedgerService.RecordResult spend(UUID u, String name, long sen, String source) {
        return spend(u, name, sen, "Expense", source, TODAY);
    }

    SummaryService.Summary summary(UUID u) {
        return inTx(() -> summaries.summary(u));
    }

    void setEssential(UUID u, long sen) {
        inTx(() -> profileService.update(u, null, null, sen, null, rev(u)));
    }

    @Test
    void onlyRecordsAfterTheBoundaryConsumeTheRemainingAmount() {
        wire(FinancialModel.Mode.V2);
        UUID u = onboarded();
        // RM25 of groceries recorded earlier today, then the user says "RM300 is still due this month".
        var early = spend(u, "Groceries", 2_500, "ESSENTIAL");
        setEssential(u, 30_000);
        var before = summary(u);
        assertThat(before.essential().usedSen()).isZero();
        assertThat(before.essential().remainingSen()).isEqualTo(30_000);
        assertThat(before.essential().windowFrom()).isEqualTo(TODAY);
        assertThat(before.plannedSen()).isEqualTo(10_000 + 30_000);

        // RM200 of rent recorded after the boundary is covered: cash and planned fall together.
        var rent = spend(u, "Rent share", 20_000, "ESSENTIAL");
        assertThat(rent.record().fundingEffect()).isEqualTo("ESSENTIAL");
        var after = rent.summary();
        assertThat(after.essential().usedSen()).isEqualTo(20_000);
        assertThat(after.essential().remainingSen()).isEqualTo(10_000);
        assertThat(after.balanceSen()).isEqualTo(before.balanceSen() - 20_000);
        assertThat(after.plannedSen()).isEqualTo(before.plannedSen() - 20_000);
        assertThat(after.flexibleSen()).isEqualTo(before.flexibleSen());

        // The earlier RM25 was already part of the old balance, so it is outside the window.
        var list = inTx(() -> ledger.list(u, new LedgerRepository.Filter("confirmed", null, null, null, null, true),
                new my.unibudget.api.Page.Request(0, 50))).data().items();
        assertThat(list).filteredOn(r -> r.id().equals(early.record().id()))
                .singleElement().satisfies(r -> assertThat(r.fundingEffect()).isEqualTo("OUTSIDE_PERIOD"));

        // A flexible purchase lowers flexible by its full amount.
        var movie = spend(u, "Movie", 1_500, null);
        assertThat(movie.record().fundingEffect()).isEqualTo("FLEXIBLE");
        assertThat(movie.summary().flexibleSen()).isEqualTo(after.flexibleSen() - 1_500);
    }

    @Test
    void overspendingHitsFlexibleAndRefundsOffsetItFirst() {
        wire(FinancialModel.Mode.V2);
        UUID u = onboarded();
        setEssential(u, 10_000);
        var start = summary(u);

        var over = spend(u, "Groceries", 12_000, "ESSENTIAL").summary();
        assertThat(over.essential().usedSen()).isEqualTo(12_000);
        assertThat(over.essential().remainingSen()).isZero();
        // Only the RM20 beyond the budget comes out of flexible.
        assertThat(over.flexibleSen()).isEqualTo(start.flexibleSen() - 2_000);

        var refunded = spend(u, "Groceries refund", 3_000, "Refund", "ESSENTIAL", TODAY).summary();
        assertThat(refunded.essential().usedSen()).isEqualTo(9_000);
        assertThat(refunded.essential().remainingSen()).isEqualTo(1_000);
        // RM20 restores the overspend; the other RM10 goes back into the budget.
        assertThat(refunded.flexibleSen()).isEqualTo(start.flexibleSen());
        assertThat(refunded.balanceSen()).isEqualTo(start.balanceSen() - 9_000);
    }

    @Test
    void fullPeriodConfirmationCountsTheWholeMonth() {
        wire(FinancialModel.Mode.V2);
        UUID u = onboarded();
        spend(u, "Groceries", 2_500, "ESSENTIAL");
        setEssential(u, 30_000);   // boundary moves: the RM25 is now outside

        var r = inTx(() -> profileService.confirmEssentialBudget(u, MONTH_START, "FULL_PERIOD", 40_000L, 40_000L,
                rev(u))).data();
        assertThat(r.profile().essentialMonthlySen()).isEqualTo(40_000);
        var e = r.summary().essential();
        assertThat(e.basisKind()).isEqualTo("FULL_PERIOD");
        assertThat(e.windowFrom()).isEqualTo(MONTH_START);
        assertThat(e.usedSen()).isEqualTo(2_500);
        assertThat(e.remainingSen()).isEqualTo(37_500);
        assertThat(e.status()).isEqualTo("CONFIRMED");

        // REMAINING from now: nothing recorded so far counts.
        var remaining = inTx(() -> profileService.confirmEssentialBudget(u, MONTH_START, "REMAINING", 20_000L, null,
                rev(u))).data();
        assertThat(remaining.summary().essential().usedSen()).isZero();
        assertThat(remaining.profile().essentialMonthlySen()).isEqualTo(40_000);   // null = unchanged

        assertThatThrownBy(() -> inTx(() -> profileService.confirmEssentialBudget(u, MONTH_START.minusMonths(1),
                "FULL_PERIOD", 1L, null, rev(u)))).isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> inTx(() -> profileService.confirmEssentialBudget(u, MONTH_START, "SOMETIMES", 1L,
                null, rev(u)))).isInstanceOf(ValidationException.class);
    }

    @Test
    void confirmIsRejectedUnlessV2IsActive() {
        wire(FinancialModel.Mode.FIELDS);
        UUID u = onboarded();
        assertThatThrownBy(() -> inTx(() -> profileService.confirmEssentialBudget(u, MONTH_START, "FULL_PERIOD",
                1L, null, rev(u)))).isInstanceOf(ConflictException.class).hasMessageContaining("not switched on");
    }

    @Test
    void aNewMonthIsProvisionalUntilConfirmed() {
        wire(FinancialModel.Mode.V2);
        UUID u = onboarded();
        jdbc.sql("update financial_profiles set essential_period_start = :p where user_id = :u")
                .param("p", MONTH_START.minusMonths(1)).param("u", u).update();

        var e = summary(u).essential();
        assertThat(e.status()).isEqualTo("NEEDS_CONFIRMATION");
        assertThat(e.provisionalSource()).isEqualTo("PREVIOUS_PERIOD_AMOUNT");
        assertThat(e.periodBudgetSen()).isEqualTo(28_000);
        assertThat(e.basisKind()).isEqualTo("FULL_PERIOD");
        // Last month's amount was a "still due" figure set after the 1st.
        assertThat(e.previousAmountWasPartial()).isTrue();

        inTx(() -> profileService.update(u, null, null, null, null, 50_000L, rev(u)));
        var monthly = summary(u).essential();
        assertThat(monthly.provisionalSource()).isEqualTo("MONTHLY_BUDGET");
        assertThat(monthly.periodBudgetSen()).isEqualTo(50_000);
        assertThat(summary(u).plannedSen()).isEqualTo(10_000 + 50_000);

        var confirmed = inTx(() -> profileService.confirmEssentialBudget(u, MONTH_START, "FULL_PERIOD", 45_000L, null,
                rev(u))).data().summary().essential();
        assertThat(confirmed.status()).isEqualTo("CONFIRMED");
        assertThat(confirmed.provisionalSource()).isNull();
        assertThat(confirmed.periodBudgetSen()).isEqualTo(45_000);
    }

    @Test
    void aSubscriptionPaymentNeverConsumesEssentials() {
        wire(FinancialModel.Mode.V2);
        UUID u = onboarded();
        setEssential(u, 30_000);
        inTx(() -> subs.create(u, new SubscriptionInput("Spotify", 1_590L, "Monthly", TODAY, true, true, rev(u))));
        var held = summary(u);
        assertThat(held.plannedSen()).isEqualTo(10_000 + 30_000 + 1_590);

        // Tagged ESSENTIAL by mistake, but it settles the renewal: the reserve is released, essentials untouched.
        var pay = spend(u, "Spotify", 1_590, "ESSENTIAL");
        assertThat(pay.record().fundingEffect()).isEqualTo("SUBSCRIPTION");
        assertThat(pay.summary().essential().usedSen()).isZero();
        assertThat(pay.summary().plannedSen()).isEqualTo(10_000 + 30_000);
        assertThat(pay.summary().flexibleSen()).isEqualTo(held.flexibleSen());

        // A second identical payment is ambiguous: neither settles, so the reserve is held again and both count
        // where they were tagged until the user links one (step 3).
        var twin = spend(u, "Spotify", 1_590, "ESSENTIAL");
        assertThat(twin.record().fundingEffect()).isEqualTo("ESSENTIAL");
        assertThat(twin.summary().essential().usedSen()).isEqualTo(3_180);
        assertThat(twin.summary().plannedSen()).isEqualTo(10_000 + 30_000 - 3_180 + 1_590);
    }

    @Test
    void backdatedAndOldRecordsAreOutsideThePeriod() {
        wire(FinancialModel.Mode.V2);
        UUID u = onboarded();
        LocalDate lastMonth = MONTH_START.minusDays(1);
        var old = spend(u, "Old groceries", 1_000, "Expense", "ESSENTIAL", lastMonth);
        assertThat(old.record().fundingEffect()).isEqualTo("OUTSIDE_PERIOD");
        assertThat(old.summary().essential().usedSen()).isZero();
    }

    @Test
    void fieldsModeShowsTheNewFieldsWithV1Numbers() {
        wire(FinancialModel.Mode.FIELDS);
        UUID u = onboarded();
        var r = spend(u, "Groceries", 2_500, "ESSENTIAL");
        var s = r.summary();
        assertThat(s.essential().calculation()).isEqualTo("STATIC");
        assertThat(s.essential().usedSen()).isZero();
        assertThat(s.essential().remainingSen()).isEqualTo(28_000);
        assertThat(s.plannedSen()).isEqualTo(10_000 + 28_000);
        assertThat(s.flexibleSen()).isEqualTo(s.balanceSen() - 38_000);
        assertThat(r.record().fundingEffect()).isEqualTo("FLEXIBLE");
    }

    @Test
    void whatIfSplitsCoveredAndUncoveredEssentialSpending() {
        wire(FinancialModel.Mode.V2);
        UUID u = onboarded();
        setEssential(u, 10_000);
        var s = summary(u);

        var covered = inTx(() -> reports.whatIf(u, "Spending", 4_000L, "ESSENTIAL")).data();
        assertThat(covered.coveredByEssentialSen()).isEqualTo(4_000);
        assertThat(covered.uncoveredSen()).isZero();
        assertThat(covered.afterSen()).isEqualTo(s.flexibleSen());
        assertThat(covered.cashAfterSen()).isEqualTo(s.balanceSen() - 4_000);
        assertThat(covered.plannedAfterSen()).isEqualTo(s.plannedSen() - 4_000);

        var partly = inTx(() -> reports.whatIf(u, "Spending", 15_000L, "ESSENTIAL")).data();
        assertThat(partly.coveredByEssentialSen()).isEqualTo(10_000);
        assertThat(partly.uncoveredSen()).isEqualTo(5_000);
        assertThat(partly.afterSen()).isEqualTo(s.flexibleSen() - 5_000);
        assertThat(partly.amountSen()).isEqualTo(15_000);

        var flexible = inTx(() -> reports.whatIf(u, "Spending", 4_000L, null)).data();
        assertThat(flexible.fundingSource()).isEqualTo("FLEXIBLE");
        assertThat(flexible.afterSen()).isEqualTo(s.flexibleSen() - 4_000);

        assertThatThrownBy(() -> inTx(() -> reports.whatIf(u, "Income", 4_000L, "ESSENTIAL")))
                .isInstanceOf(ValidationException.class);
        // Read-only: nothing changed.
        assertThat(summary(u)).isEqualTo(s);
    }

    @Test
    void v1IgnoresTheTagAndTheNewFields() {
        wire(FinancialModel.Mode.V1);
        UUID u = onboarded();
        var r = spend(u, "Groceries", 2_500, "ESSENTIAL").summary();
        assertThat(r.plannedSen()).isEqualTo(10_000 + 28_000);
        var w = inTx(() -> reports.whatIf(u, "Spending", 4_000L, "ESSENTIAL")).data();
        assertThat(w.coveredByEssentialSen()).isNull();
        assertThat(w.afterSen()).isEqualTo(r.flexibleSen() - 4_000);
    }
}
