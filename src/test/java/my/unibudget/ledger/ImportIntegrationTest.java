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
import my.unibudget.common.ApiException;
import my.unibudget.common.ValidationException;
import my.unibudget.config.AppProperties;
import my.unibudget.consistency.RevisionGuard;
import my.unibudget.ledger.LedgerService.ImportRequest;
import my.unibudget.ledger.LedgerService.ImportRow;
import my.unibudget.ledger.LedgerService.RowOutcome;
import my.unibudget.plans.PlanRepository;
import my.unibudget.plans.PlanService;
import my.unibudget.subscriptions.SubscriptionRepository;
import my.unibudget.subscriptions.SubscriptionService;
import my.unibudget.support.TestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** POST /transactions/import (contract §05 and its "Import historical expense 2,000" test vector). */
class ImportIntegrationTest {

    static final LocalDate TODAY = LocalDate.of(2026, 12, 3);

    TransactionTemplate tx;
    RevisionGuard revisions;
    SummaryService summaries;
    LedgerService ledger;
    LedgerRepository repo;
    OnboardingService onboarding;

    @BeforeEach
    void wire() {
        JdbcClient jdbc = TestDatabase.jdbc();
        tx = TestDatabase.tx();
        Clock clock = Clock.fixed(TODAY.atStartOfDay(ZoneOffset.ofHours(8)).toInstant(), ZoneId.of("Asia/Kuala_Lumpur"));
        ProfileRepository profiles = new ProfileRepository(jdbc, new AppProperties(ZoneId.of("Asia/Kuala_Lumpur"), null, null));
        repo = new LedgerRepository(jdbc);
        revisions = new RevisionGuard(jdbc);
        summaries = new SummaryService(jdbc, clock);
        PlanRepository planRepo = new PlanRepository(jdbc);
        PlanService plans = new PlanService(planRepo, summaries, revisions, profiles);
        ledger = new LedgerService(repo, summaries, revisions, profiles, clock);
        SubscriptionService subs = new SubscriptionService(new SubscriptionRepository(jdbc), summaries, revisions,
                profiles, clock);
        BootstrapService bootstrap = new BootstrapService(new AccountService(jdbc), profiles, repo, ledger, plans,
                summaries, revisions, JsonMapper.builder().build(), subs, new my.unibudget.more.PreferenceService(jdbc));
        onboarding = new OnboardingService(profiles, planRepo, repo, revisions, bootstrap,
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
                10_000L, "Langkawi", "Short-term", 150_000L, 15_000L, LocalDate.of(2027, 3, 1), List.of(), 0L)));
        return u;
    }

    static ImportRow row(String id, String name, long sen, String type, String category, LocalDate date, String fp) {
        return new ImportRow(id, name, sen, type, category, date, null, fp, false);
    }

    LedgerService.ImportResult run(UUID u, ImportRow... rows) {
        return inTx(() -> ledger.importHistory(u, new ImportRequest("openingHistory", List.of(rows), rev(u)))).data();
    }

    @Test
    void historyImportNeverChangesCashAndRepeatsAreSkipped() {
        UUID u = onboarded();
        var first = run(u, row("r1", "Campus Cafe", 2_000, "Expense", "Food & Beverage", TODAY, "fp_a"));
        assertThat(first.rows()).extracting(RowOutcome::status).containsExactly("confirmed");
        assertThat(first.summary().balanceSen()).isEqualTo(85_000);
        assertThat(first.summary().monthExpenseSen()).isZero();
        assertThat(first.summary().todayExpenseSen()).isZero();

        long before = rev(u);
        var again = run(u, row("r1", "Campus Cafe", 2_000, "Expense", "Food & Beverage", TODAY, "fp_a"));
        assertThat(again.rows()).extracting(RowOutcome::status, RowOutcome::reason)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("skipped", "EXACT_IMPORT_DUPLICATE"));
        assertThat(rev(u)).isEqualTo(before);   // nothing written, no revision bump

        // Editing the imported record keeps its protected fingerprint and history flag.
        UUID id = first.rows().getFirst().id();
        inTx(() -> ledger.update(u, id, new RecordInput("Campus Cafe (edited)", 2_100L, null, null, null, null, null,
                null, null, rev(u))));
        LedgerRecord edited = repo.find(u, id).orElseThrow();
        assertThat(edited.history()).isTrue();
        assertThat(edited.importFingerprint()).isEqualTo("fp_a");
        assertThat(inTx(() -> summaries.summary(u)).balanceSen()).isEqualTo(85_000);
        assertThat(run(u, row("r9", "Other name", 1, "Expense", "Other", TODAY, "fp_a")).rows().getFirst().reason())
                .isEqualTo("EXACT_IMPORT_DUPLICATE");

        // Deleted rows can be imported again by a new, intentional request.
        inTx(() -> ledger.delete(u, id, rev(u)));
        assertThat(run(u, row("r1", "Campus Cafe", 2_000, "Expense", "Food & Beverage", TODAY, "fp_a")).rows()
                .getFirst().status()).isEqualTo("confirmed");
    }

    @Test
    void rowOutcomesFollowRc6ReviewStatus() {
        UUID u = onboarded();
        var r = run(u,
                row("ok", "Grab", 800, "Expense", "Transport", TODAY, "fp_1"),
                row("review", "TNG transaction (check description)", 500, "Expense", null, TODAY, "fp_2"),
                row("notype", "Unknown", 300, null, "Other", TODAY, "fp_3"),
                row("dup", "grab ", 800, "Expense", "Transport", TODAY, "fp_4"),
                row("again", "Grab", 800, "Expense", "Transport", TODAY, "fp_1"),
                new ImportRow("kept", "GRAB", 800L, "Expense", "Transport", TODAY,
                        "TNG PDF row:REF123456789", "fp_5", true));
        assertThat(r.rows()).extracting(RowOutcome::clientMutationId, RowOutcome::status, RowOutcome::reason)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("ok", "confirmed", null),
                        org.assertj.core.groups.Tuple.tuple("review", "pending", "NEEDS_REVIEW"),
                        org.assertj.core.groups.Tuple.tuple("notype", "pending", "NEEDS_REVIEW"),
                        org.assertj.core.groups.Tuple.tuple("dup", "pending", "POSSIBLE_DUPLICATE"),
                        org.assertj.core.groups.Tuple.tuple("again", "skipped", "EXACT_IMPORT_DUPLICATE"),
                        org.assertj.core.groups.Tuple.tuple("kept", "confirmed", null));
        assertThat(r.confirmedCount()).isEqualTo(2);
        assertThat(r.pendingCount()).isEqualTo(3);
        assertThat(r.skippedCount()).isEqualTo(1);
        assertThat(r.summary().draftCount()).isEqualTo(3);
        assertThat(r.summary().balanceSen()).isEqualTo(85_000);
        // The raw statement reference never becomes a visible note.
        assertThat(repo.find(u, r.rows().get(5).id()).orElseThrow().note()).isEmpty();
    }

    @Test
    void malformedRequestsAreRejectedWholeAndStaleRevisionsChangeNothing() {
        UUID u = onboarded();
        assertThatThrownBy(() -> inTx(() -> ledger.importHistory(u, new ImportRequest("openingHistory",
                List.of(row("a", "X", 100, "Expense", "Other", TODAY, null)), rev(u)))))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> inTx(() -> ledger.importHistory(u, new ImportRequest("replace",
                List.of(row("a", "X", 100, "Expense", "Other", TODAY, "fp")), rev(u)))))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> inTx(() -> ledger.importHistory(u, new ImportRequest("openingHistory",
                List.of(row("a", "X", 100, "Expense", "Other", TODAY.plusDays(1), "fp")), rev(u)))))
                .isInstanceOf(ValidationException.class);
        long stale = rev(u) - 1;
        assertThatThrownBy(() -> inTx(() -> ledger.importHistory(u, new ImportRequest("openingHistory",
                List.of(row("a", "X", 100, "Expense", "Other", TODAY, "fp")), stale))))
                .isInstanceOf(ApiException.class).hasMessageContaining("Refresh");
        assertThat(inTx(() -> summaries.summary(u)).draftCount()).isZero();
    }
}
