package my.unibudget.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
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
import my.unibudget.api.ApiResponse;
import my.unibudget.common.ApiException;
import my.unibudget.config.AppProperties;
import my.unibudget.consistency.RevisionGuard;
import my.unibudget.plans.PlanRepository;
import my.unibudget.support.TestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Contract v0.1 §11 / schema §09 test vectors against a real PostgreSQL with the production migrations.
 * Skipped (with a reason) when no test database is configured.
 */
class LedgerIntegrationTest {

    static final LocalDate TODAY = LocalDate.of(2026, 12, 2);

    JdbcClient jdbc;
    TransactionTemplate tx;
    LedgerService ledger;
    OnboardingService onboarding;
    SummaryService summaries;
    RevisionGuard revisions;

    @BeforeEach
    void wire() {
        jdbc = TestDatabase.jdbc();
        tx = TestDatabase.tx();
        Clock clock = Clock.fixed(TODAY.atStartOfDay(ZoneOffset.ofHours(8)).toInstant(), ZoneId.of("Asia/Kuala_Lumpur"));
        AppProperties props = new AppProperties(ZoneId.of("Asia/Kuala_Lumpur"), null, null);
        LedgerRepository repo = new LedgerRepository(jdbc);
        ProfileRepository profiles = new ProfileRepository(jdbc, props);
        PlanRepository plans = new PlanRepository(jdbc);
        revisions = new RevisionGuard(jdbc);
        summaries = new SummaryService(jdbc, clock);
        ledger = new LedgerService(repo, summaries, revisions, profiles, clock);
        JsonMapper json = JsonMapper.builder().build();
        BootstrapService bootstrap = new BootstrapService(new AccountService(jdbc), profiles, repo, ledger,
                new my.unibudget.plans.PlanService(plans, summaries, revisions, profiles), summaries, revisions, json, new my.unibudget.subscriptions.SubscriptionService(new my.unibudget.subscriptions.SubscriptionRepository(jdbc), summaries, revisions, profiles, clock), new my.unibudget.more.PreferenceService(jdbc));
        onboarding = new OnboardingService(profiles, plans, repo, revisions, bootstrap, json, clock);
    }

    <T> T inTx(Supplier<T> s) {
        return tx.execute(st -> s.get());
    }

    /** New account onboarded with the contract's numbers: cash 85,000; planned 53,000 (essentials + reserve + goal). */
    UUID onboarded(long goalAllocation) {
        UUID u = TestDatabase.newAccount();
        inTx(() -> onboarding.complete(u, new OnboardingService.CompleteRequest("Darren", 85_000L, 120_000L, null,
                28_000L, 10_000L, "Langkawi", "Short-term", 150_000L, goalAllocation, LocalDate.of(2027, 3, 1),
                List.of(), 0L)));
        return u;
    }

    long rev(UUID u) {
        return revisions.current(u);
    }

    RecordInput expense(String name, long sen, long expectedRevision) {
        return new RecordInput(name, sen, "Expense", "Food & Beverage", "Manual Entry", TODAY, "", null, null, expectedRevision);
    }

    @Test
    void onboardingSetsAnchorPlanAndPlannedFunds() {
        UUID u = onboarded(15_000);
        SummaryService.Summary s = inTx(() -> summaries.summary(u));
        assertThat(s.balanceSen()).isEqualTo(85_000);
        assertThat(s.plannedSen()).isEqualTo(53_000);
        assertThat(s.flexibleSen()).isEqualTo(32_000);
        assertThat(rev(u)).isEqualTo(1);
    }

    @Test
    void onboardingTwiceIsRejected() {
        UUID u = onboarded(0);
        assertThatThrownBy(() -> inTx(() -> onboarding.complete(u, new OnboardingService.CompleteRequest("D", 1L, 0L,
                null, 0L, 0L, null, null, null, null, null, List.of(), 1L))))
                .extracting(e -> ((ApiException) e).code()).isEqualTo("ALREADY_ONBOARDED");
    }

    @Test
    void expenseEditDeleteVector() {
        UUID u = onboarded(0);
        ApiResponse<LedgerService.RecordResult> created = inTx(() -> ledger.create(u, expense("Lunch", 1_250, rev(u))));
        assertThat(created.data().summary().balanceSen()).isEqualTo(83_750);
        UUID id = created.data().record().id();
        ApiResponse<LedgerService.RecordResult> edited = inTx(() -> ledger.update(u, id,
                new RecordInput(null, 1_500L, null, null, null, null, null, null, null, rev(u))));
        assertThat(edited.data().summary().balanceSen()).isEqualTo(83_500);
        LedgerService.DeletionPreview p = inTx(() -> ledger.deletionPreview(u, id)).data();
        assertThat(p.balanceBeforeSen()).isEqualTo(83_500);
        assertThat(p.balanceAfterSen()).isEqualTo(85_000);
        assertThat(inTx(() -> ledger.delete(u, id, rev(u))).data().summary().balanceSen()).isEqualTo(85_000);
    }

    @Test
    void staleDeleteChangesNothingAndRetryDoesNotDoubleReverse() {
        UUID u = onboarded(0);
        UUID id = inTx(() -> ledger.create(u, expense("Lunch", 1_250, rev(u)))).data().record().id();
        long stale = rev(u) - 1;
        assertThatThrownBy(() -> inTx(() -> ledger.delete(u, id, stale)))
                .extracting(e -> ((ApiException) e).code()).isEqualTo("STALE_REVISION");
        long before = rev(u);
        inTx(() -> ledger.delete(u, id, before));
        assertThatThrownBy(() -> inTx(() -> ledger.delete(u, id, before)))
                .extracting(e -> ((ApiException) e).code()).isEqualTo("STALE_REVISION");
        assertThat(inTx(() -> summaries.balance(u))).isEqualTo(85_000);
    }

    @Test
    void refundAddsTransferNeutralDraftNoImpact() {
        UUID u = onboarded(0);
        inTx(() -> ledger.create(u, new RecordInput("Shopee refund", 500L, "Refund", "Shopping", "Manual Entry", TODAY,
                "", null, null, rev(u))));
        inTx(() -> ledger.create(u, new RecordInput("To savings", 1_000L, "Transfer", "Other", "Manual Entry", TODAY,
                "", null, null, rev(u))));
        inTx(() -> ledger.createDraft(u, new RecordInput("Grab", 1_000L, "Expense", "Transport", "Smart Voice Recorder",
                TODAY, "", null, null, rev(u))));
        SummaryService.Summary s = inTx(() -> summaries.summary(u));
        assertThat(s.balanceSen()).isEqualTo(85_500);
        assertThat(s.draftCount()).isEqualTo(1);
        assertThat(s.monthExpenseSen()).isEqualTo(-500);   // net expense: refund offsets
    }

    @Test
    void confirmProcessesReadyDraftsOnlyAndKeepsIds() {
        UUID u = onboarded(0);
        UUID ready = inTx(() -> ledger.createDraft(u, new RecordInput("Nasi Lemak", 550L, "Expense", "Food & Beverage",
                "Smart Voice Recorder", TODAY, "", null, null, rev(u)))).data().draft().draft().id();
        UUID incomplete = inTx(() -> ledger.createDraft(u, new RecordInput("Digital Services", 1_290L, "Expense",
                "Uncategorised", "TNG History Import", TODAY, "", null, null, rev(u)))).data().draft().draft().id();
        UUID dup = inTx(() -> ledger.createDraft(u, new RecordInput("nasi lemak", 550L, "Expense", "Food & Beverage",
                "Smart Voice Recorder", TODAY, "", null, null, rev(u)))).data().draft().draft().id();
        UUID missing = UUID.randomUUID();
        LedgerService.ConfirmResult r = inTx(() -> ledger.confirm(u, List.of(ready, incomplete, dup, missing), rev(u))).data();
        assertThat(r.confirmed()).extracting(LedgerRecord::id).containsExactly(ready);
        assertThat(r.skipped()).extracting(LedgerService.Skipped::reason)
                .containsExactly("NEEDS_REVIEW", "POSSIBLE_DUPLICATE", "NOT_FOUND");
        assertThat(r.summary().balanceSen()).isEqualTo(84_450);
        // Keep both resolves only the fuzzy duplicate
        inTx(() -> ledger.keepBoth(u, dup, rev(u)));
        assertThat(inTx(() -> ledger.confirm(u, List.of(dup), rev(u))).data().confirmed()).hasSize(1);
        assertThat(inTx(() -> summaries.balance(u))).isEqualTo(83_900);
    }

    @Test
    void notificationDraftRequiresExplicitTypeAndCategoryBeforeConfirmation() {
        UUID u = onboarded(0);
        var detected = inTx(() -> ledger.createDraft(u, new RecordInput("TNG payment", 650L, null,
                "Uncategorised", "Notification Detector", TODAY, "", null, "detector-test", rev(u)))).data();
        UUID id = detected.draft().draft().id();
        assertThat(detected.draft().reviewStatus()).isEqualTo("NEEDS_REVIEW");
        assertThat(detected.draft().draft().type()).isNull();
        assertThat(detected.draft().draft().typeReview()).isTrue();
        assertThat(detected.summary().balanceSen()).isEqualTo(85_000);
        assertThat(detected.summary().monthExpenseSen()).isZero();
        assertThat(detected.summary().draftCount()).isEqualTo(1);

        // Editing only the category must not clear the unknown-type guard.
        var categoryOnly = inTx(() -> ledger.updateDraft(u, id, new RecordInput(null, null, null,
                "Food & Beverage", null, null, null, null, null, rev(u)))).data();
        assertThat(categoryOnly.draft().draft().typeReview()).isTrue();
        assertThat(categoryOnly.draft().reviewStatus()).isEqualTo("NEEDS_REVIEW");
        var blocked = inTx(() -> ledger.confirm(u, List.of(id), rev(u))).data();
        assertThat(blocked.confirmed()).isEmpty();
        assertThat(blocked.skipped()).extracting(LedgerService.Skipped::reason).containsExactly("NEEDS_REVIEW");
        assertThat(blocked.summary().balanceSen()).isEqualTo(85_000);

        var reviewed = inTx(() -> ledger.updateDraft(u, id, new RecordInput("Campus lunch", null,
                "Expense", null, null, null, null, null, null, rev(u)))).data();
        assertThat(reviewed.draft().draft().typeReview()).isFalse();
        assertThat(reviewed.draft().reviewStatus()).isEqualTo("READY");
        assertThat(reviewed.summary().balanceSen()).isEqualTo(85_000);
        var confirmed = inTx(() -> ledger.confirm(u, List.of(id), rev(u))).data();
        assertThat(confirmed.confirmed()).extracting(LedgerRecord::id).containsExactly(id);
        assertThat(confirmed.summary().balanceSen()).isEqualTo(84_350);
    }

    @Test
    void notificationWithUnknownTypeCannotBeCreatedAsConfirmed() {
        UUID u = onboarded(0);
        assertThatThrownBy(() -> inTx(() -> ledger.create(u, new RecordInput("TNG payment", 650L, null,
                "Other", "Notification Detector", TODAY, "", null, null, rev(u)))))
                .isInstanceOf(my.unibudget.common.ValidationException.class);
        assertThat(inTx(() -> summaries.balance(u))).isEqualTo(85_000);
    }

    @Test
    void exactImportFingerprintIsSkipped() {
        UUID u = onboarded(0);
        RecordInput row = new RecordInput("Campus Cafe", 1_250L, "Expense", "Food & Beverage", "TNG History Import",
                LocalDate.of(2026, 11, 30), "", "fp-demo-1", "row_1", null);
        inTx(() -> ledger.createDraft(u, withRevision(row, rev(u))));
        assertThatThrownBy(() -> inTx(() -> ledger.createDraft(u, withRevision(row, rev(u)))))
                .extracting(e -> ((ApiException) e).code()).isEqualTo("EXACT_IMPORT_DUPLICATE");
    }

    @Test
    void historyRowsNeverChangeCashOrMonthSpending() {
        UUID u = TestDatabase.newAccount();
        inTx(() -> onboarding.complete(u, new OnboardingService.CompleteRequest("D", 85_000L, 0L, null, 0L, 0L, null,
                null, null, null, null, List.of(new OnboardingService.HistoryRow("Old lunch", 2_000L, "Expense",
                "Food & Beverage", TODAY, "", "fp-h-1")), 0L)));
        SummaryService.Summary s = inTx(() -> summaries.summary(u));
        assertThat(s.balanceSen()).isEqualTo(85_000);
        assertThat(s.monthExpenseSen()).isZero();
    }

    @Test
    void balanceCorrectionIsSeparateFromSpending() {
        UUID u = onboarded(0);
        LedgerService.AdjustmentResult a = inTx(() -> ledger.correctBalance(u, 80_000, " cash I forgot ", rev(u))).data();
        assertThat(a.adjustment().deltaSen()).isEqualTo(-5_000);
        assertThat(a.summary().balanceSen()).isEqualTo(80_000);
        assertThat(a.summary().monthExpenseSen()).isZero();
        assertThatThrownBy(() -> inTx(() -> ledger.correctBalance(u, 80_000, "same", rev(u))))
                .extracting(e -> ((ApiException) e).code()).isEqualTo("BALANCE_UNCHANGED");
    }

    @Test
    void otherAccountsRecordsAreNotFound() {
        UUID a = onboarded(0);
        UUID b = onboarded(0);
        UUID aRecord = inTx(() -> ledger.create(a, expense("Lunch", 1_250, rev(a)))).data().record().id();
        assertThatThrownBy(() -> inTx(() -> ledger.delete(b, aRecord, rev(b))))
                .extracting(e -> ((ApiException) e).status()).isEqualTo(404);
        assertThatThrownBy(() -> inTx(() -> ledger.deletionPreview(b, aRecord)))
                .extracting(e -> ((ApiException) e).status()).isEqualTo(404);
        assertThat(inTx(() -> summaries.balance(a))).isEqualTo(83_750);
    }

    @Test
    void writesBeforeOnboardingAreRejected() {
        UUID u = TestDatabase.newAccount();
        assertThatThrownBy(() -> inTx(() -> ledger.create(u, expense("Lunch", 100, 0))))
                .extracting(e -> ((ApiException) e).code()).isEqualTo("ONBOARDING_REQUIRED");
    }

    static RecordInput withRevision(RecordInput r, long rev) {
        return new RecordInput(r.name(), r.amountSen(), r.type(), r.category(), r.source(), r.date(), r.note(),
                r.importFingerprint(), r.clientMutationId(), rev);
    }
}
