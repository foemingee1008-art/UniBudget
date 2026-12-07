package my.unibudget.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import my.unibudget.account.AccountService;
import my.unibudget.account.BootstrapService;
import my.unibudget.account.OnboardingService;
import my.unibudget.account.ProfileRepository;
import my.unibudget.account.ProfileService;
import my.unibudget.common.ValidationException;
import my.unibudget.config.AppProperties;
import my.unibudget.consistency.RevisionGuard;
import my.unibudget.plans.PlanRepository;
import my.unibudget.plans.PlanService;
import my.unibudget.subscriptions.SubscriptionRepository;
import my.unibudget.subscriptions.SubscriptionService;
import my.unibudget.subscriptions.SubscriptionService.SubscriptionInput;
import my.unibudget.support.TestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Financial model v2, rollout step 1, against a real database: fundingSource is stored and validated without
 * changing any balance, the essential boundary is recorded, and subscription detection phase A works.
 */
class FinancialModelStep1IntegrationTest {

    static final LocalDate TODAY = LocalDate.of(2026, 12, 3);

    JdbcClient jdbc;
    TransactionTemplate tx;
    RevisionGuard revisions;
    SummaryService summaries;
    LedgerService ledger;
    ProfileService profileService;
    SubscriptionService subs;
    OnboardingService onboarding;

    @BeforeEach
    void wire() {
        jdbc = TestDatabase.jdbc();
        tx = TestDatabase.tx();
        Clock clock = Clock.fixed(TODAY.atTime(12, 0).toInstant(ZoneOffset.ofHours(8)), ZoneId.of("Asia/Kuala_Lumpur"));
        ProfileRepository profiles = new ProfileRepository(jdbc, new AppProperties(ZoneId.of("Asia/Kuala_Lumpur"), null, null));
        LedgerRepository ledgerRepo = new LedgerRepository(jdbc);
        revisions = new RevisionGuard(jdbc);
        summaries = new SummaryService(jdbc, clock);
        PlanRepository planRepo = new PlanRepository(jdbc);
        PlanService plans = new PlanService(planRepo, summaries, revisions, profiles);
        ledger = new LedgerService(ledgerRepo, summaries, revisions, profiles, clock);
        subs = new SubscriptionService(new SubscriptionRepository(jdbc), summaries, revisions, profiles, clock);
        AccountService accounts = new AccountService(jdbc);
        profileService = new ProfileService(profiles, revisions, summaries, accounts, clock);
        BootstrapService bootstrap = new BootstrapService(accounts, profiles, ledgerRepo, ledger, plans, summaries,
                revisions, JsonMapper.builder().build(), subs, new my.unibudget.more.PreferenceService(jdbc));
        onboarding = new OnboardingService(profiles, planRepo, ledgerRepo, revisions, bootstrap,
                JsonMapper.builder().build(), clock);
    }

    <T> T inTx(Supplier<T> s) {
        return tx.execute(st -> s.get());
    }

    long rev(UUID u) {
        return revisions.current(u);
    }

    UUID onboarded() {
        UUID u = TestDatabase.newAccount();
        inTx(() -> onboarding.complete(u, new OnboardingService.CompleteRequest("D", 85_000L, 0L, null, 28_000L,
                10_000L, null, null, null, null, null, List.of(), 0L)));
        return u;
    }

    RecordInput expense(UUID u, String name, Long sen, String category, String fundingSource) {
        return new RecordInput(name, sen, "Expense", category, "Manual Entry", TODAY, "", null, null, rev(u),
                fundingSource);
    }

    static RecordInput patch(UUID u, String type, String fundingSource, long revision) {
        return new RecordInput(null, null, type, null, null, null, null, null, null, revision, fundingSource);
    }

    @Test
    void fundingSourceIsStoredButChangesNoBalanceInStep1() {
        UUID u = onboarded();
        var before = inTx(() -> summaries.summary(u));
        var essential = inTx(() -> ledger.create(u, expense(u, "Nasi lemak", 2_000L, "Food & Beverage", "ESSENTIAL")));
        var plain = inTx(() -> ledger.create(u, expense(u, "Movie", 2_000L, "Entertainment", null)));
        assertThat(essential.data().record().fundingSource()).isEqualTo("ESSENTIAL");
        assertThat(plain.data().record().fundingSource()).isNull();
        // v1 calculation: both expenses lower flexible by their amount; the tag has no effect yet.
        var after = plain.data().summary();
        assertThat(after.balanceSen()).isEqualTo(before.balanceSen() - 4_000);
        assertThat(after.plannedSen()).isEqualTo(before.plannedSen());
        assertThat(after.flexibleSen()).isEqualTo(before.flexibleSen() - 4_000);
    }

    @Test
    void editsKeepOrClearTheSourceSafely() {
        UUID u = onboarded();
        UUID id = inTx(() -> ledger.create(u, expense(u, "Bus", 300L, "Transport", "ESSENTIAL"))).data().record().id();

        // An older app edits without the field: unchanged.
        var renamed = inTx(() -> ledger.update(u, id, new RecordInput("Bus to campus", null, null, null, null, null,
                null, null, null, rev(u))));
        assertThat(renamed.data().record().fundingSource()).isEqualTo("ESSENTIAL");

        // An older app changes the type to Income: the source is cleared instead of failing.
        var income = inTx(() -> ledger.update(u, id, patch(u, "Income", null, rev(u))));
        assertThat(income.data().record().type()).isEqualTo("Income");
        assertThat(income.data().record().fundingSource()).isNull();

        // Sending a source with Income or Transfer is an error, on create and on edit.
        assertThatThrownBy(() -> inTx(() -> ledger.update(u, id, patch(u, null, "FLEXIBLE", rev(u)))))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> inTx(() -> ledger.create(u, new RecordInput("Allowance", 5_000L, "Income",
                "Allowance", "Manual Entry", TODAY, "", null, null, rev(u), "ESSENTIAL"))))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> inTx(() -> ledger.create(u, expense(u, "X", 100L, "Other", "PLAN"))))
                .isInstanceOf(ValidationException.class);

        // Refunds may carry a source; switching back to Expense with an explicit source works.
        var back = inTx(() -> ledger.update(u, id, patch(u, "Refund", "FLEXIBLE", rev(u))));
        assertThat(back.data().record().fundingSource()).isEqualTo("FLEXIBLE");
    }

    @Test
    void draftsKeepTheirSourceThroughConfirmation() {
        UUID u = onboarded();
        var draft = inTx(() -> ledger.createDraft(u, new RecordInput("Groceries", 4_500L, "Expense", "Daily Essentials",
                "Receipt Scan", TODAY, "", null, null, rev(u), "ESSENTIAL")));
        UUID id = draft.data().draft().draft().id();
        var confirmed = inTx(() -> ledger.confirm(u, List.of(id), rev(u)));
        assertThat(confirmed.data().confirmed()).singleElement()
                .satisfies(r -> assertThat(r.fundingSource()).isEqualTo("ESSENTIAL"));
    }

    record Basis(long essentialSen, Instant basisAt, String kind, LocalDate periodStart) {
    }

    Basis basis(UUID u) {
        return jdbc.sql("select essential_sen, essential_basis_at, essential_basis_kind, essential_period_start"
                        + " from financial_profiles where user_id = :u").param("u", u)
                .query((rs, n) -> new Basis(rs.getLong(1), rs.getTimestamp(2).toInstant(), rs.getString(3),
                        rs.getObject(4, LocalDate.class))).single();
    }

    @Test
    void essentialBoundaryIsRecordedAndMovesOnlyWhenTheAmountChanges() {
        UUID u = onboarded();
        Basis start = basis(u);
        assertThat(start.kind()).isEqualTo("REMAINING");
        assertThat(start.periodStart()).isEqualTo(LocalDate.of(2026, 12, 1));

        // An app that sends every field again, with the same essential amount: the boundary stays.
        inTx(() -> profileService.update(u, 1_000L, null, 28_000L, null, rev(u)));
        assertThat(basis(u).basisAt()).isEqualTo(start.basisAt());

        // A changed amount means "still due from now": the boundary moves.
        inTx(() -> profileService.update(u, null, null, 20_000L, null, rev(u)));
        Basis moved = basis(u);
        assertThat(moved.essentialSen()).isEqualTo(20_000);
        assertThat(moved.basisAt()).isAfter(start.basisAt());
        assertThat(moved.kind()).isEqualTo("REMAINING");
    }

    @Test
    void phaseADetectsTheConfirmedGoogleSubscriptionPayment() {
        UUID u = onboarded();
        inTx(() -> subs.create(u, new SubscriptionInput("YouTube Premium", 890L, "Monthly", TODAY.plusDays(4), true,
                true, rev(u))));
        inTx(() -> ledger.create(u, expense(u, "Google", 890L, "Subscriptions", null)));
        // Older than 60 days with the category only: not suggested (no flood of old payments).
        inTx(() -> ledger.create(u, new RecordInput("Kedai Digital", 1_000L, "Expense", "Subscriptions",
                "Manual Entry", TODAY.minusDays(70), "", null, null, rev(u))));

        var overview = inTx(() -> subs.overview(u));
        assertThat(overview.suggestions()).singleElement().satisfies(s -> {
            assertThat(s.name()).isEqualTo("Google");
            assertThat(s.reason()).isEqualTo("CATEGORY");
            assertThat(s.existingSubscriptionId()).isNull();
            assertThat(s.possibleMatches()).singleElement()
                    .satisfies(m -> assertThat(m.name()).isEqualTo("YouTube Premium"));
        });

        // Dismissing never changes the transaction and the suggestion does not return.
        UUID paymentId = overview.suggestions().getFirst().id();
        inTx(() -> subs.resolve(u, paymentId, new SubscriptionService.ResolveRequest("dismiss", null, rev(u))));
        assertThat(inTx(() -> subs.overview(u)).suggestions()).isEmpty();
        assertThat(inTx(() -> ledger.list(u, new LedgerRepository.Filter("confirmed", null, null, null, null, true),
                new my.unibudget.api.Page.Request(0, 50))).data().items())
                .anySatisfy(r -> assertThat(r.id()).isEqualTo(paymentId));
    }
}
