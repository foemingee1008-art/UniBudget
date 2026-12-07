package my.unibudget.subscriptions;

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
import my.unibudget.config.AppProperties;
import my.unibudget.consistency.RevisionGuard;
import my.unibudget.ledger.LedgerRepository;
import my.unibudget.ledger.LedgerService;
import my.unibudget.ledger.RecordInput;
import my.unibudget.ledger.SummaryService;
import my.unibudget.plans.PlanRepository;
import my.unibudget.plans.PlanService;
import my.unibudget.subscriptions.SubscriptionService.SubscriptionInput;
import my.unibudget.subscriptions.SubscriptionService.SubscriptionPatch;
import my.unibudget.support.TestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Subscriptions against a real database: planned funds, uniqueness, detection and seen state. */
class SubscriptionIntegrationTest {

    static final LocalDate TODAY = LocalDate.of(2026, 12, 3);

    TransactionTemplate tx;
    RevisionGuard revisions;
    SummaryService summaries;
    SubscriptionService subs;
    LedgerService ledger;
    BootstrapService bootstrap;
    OnboardingService onboarding;

    @BeforeEach
    void wire() {
        JdbcClient jdbc = TestDatabase.jdbc();
        tx = TestDatabase.tx();
        Clock clock = Clock.fixed(TODAY.atStartOfDay(ZoneOffset.ofHours(8)).toInstant(), ZoneId.of("Asia/Kuala_Lumpur"));
        ProfileRepository profiles = new ProfileRepository(jdbc, new AppProperties(ZoneId.of("Asia/Kuala_Lumpur"), null, null));
        LedgerRepository ledgerRepo = new LedgerRepository(jdbc);
        revisions = new RevisionGuard(jdbc);
        summaries = new SummaryService(jdbc, clock);
        PlanRepository planRepo = new PlanRepository(jdbc);
        PlanService plans = new PlanService(planRepo, summaries, revisions, profiles);
        ledger = new LedgerService(ledgerRepo, summaries, revisions, profiles, clock);
        subs = new SubscriptionService(new SubscriptionRepository(jdbc), summaries, revisions, profiles, clock);
        bootstrap = new BootstrapService(new AccountService(jdbc), profiles, ledgerRepo, ledger, plans, summaries,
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

    /** Cash 85,000; planned 53,000; flexible 32,000 (contract vector). */
    UUID onboarded() {
        UUID u = TestDatabase.newAccount();
        inTx(() -> onboarding.complete(u, new OnboardingService.CompleteRequest("D", 85_000L, 0L, null, 28_000L,
                10_000L, "Langkawi", "Short-term", 150_000L, 15_000L, LocalDate.of(2027, 3, 1), List.of(), 0L)));
        return u;
    }

    SubscriptionInput input(String name, long sen, LocalDate date, boolean reserve, long revision) {
        return new SubscriptionInput(name, sen, "Monthly", date, date != null, reserve, revision);
    }

    UUID pay(UUID u, String name, long sen, LocalDate date) {
        return inTx(() -> ledger.create(u, new RecordInput(name, sen, "Expense", "Subscriptions", "Manual Entry", date,
                "", null, null, rev(u)))).data().record().id();
    }

    static SubscriptionPatch only(Boolean active, Long revision) {
        return new SubscriptionPatch(false, null, false, null, false, null, false, null, null, null, active, revision);
    }

    @Test
    void aReservedRenewalLowersFlexibleWithoutTouchingCash() {
        UUID u = onboarded();
        var created = inTx(() -> subs.create(u, input("Netflix", 5_500, TODAY, true, rev(u))));
        assertThat(created.data().subscription().reserveCounted()).isTrue();
        assertThat(created.data().summary().balanceSen()).isEqualTo(85_000);
        assertThat(created.data().summary().plannedSen()).isEqualTo(58_500);
        assertThat(created.data().summary().flexibleSen()).isEqualTo(26_500);

        // Paying that exact renewal on its due date: cash drops once, the reserve is released (no double count).
        pay(u, "netflix", 5_500, TODAY);
        var s = inTx(() -> summaries.summary(u));
        assertThat(s.balanceSen()).isEqualTo(79_500);
        assertThat(s.plannedSen()).isEqualTo(53_000);
        assertThat(s.flexibleSen()).isEqualTo(26_500);

        // Stop tracking: nothing reserved, cash unchanged.
        UUID id = created.data().subscription().id();
        pay(u, "Lunch", 1_000, TODAY);
        var stopped = inTx(() -> subs.update(u, id, only(false, rev(u))));
        assertThat(stopped.data().subscription().active()).isFalse();
        assertThat(stopped.data().summary().balanceSen()).isEqualTo(78_500);
    }

    @Test
    void validationAndUniqueNames() {
        UUID u = onboarded();
        inTx(() -> subs.create(u, input("Google One", 850, TODAY.plusDays(3), false, rev(u))));
        assertThatThrownBy(() -> inTx(() -> subs.create(u, input("  google   ONE ", 900, null, false, rev(u)))))
                .isInstanceOf(ApiException.class).hasMessageContaining("Some fields need attention");
        assertThatThrownBy(() -> inTx(() -> subs.create(u, input("Spotify", 0, null, false, rev(u)))))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> inTx(() -> subs.create(u, input("Spotify", 100_000_000, null, false, rev(u)))))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> inTx(() -> subs.create(u, input("Spotify", 1_590, null, true, rev(u)))))
                .isInstanceOf(ApiException.class);   // reserve needs a date
        assertThatThrownBy(() -> inTx(() -> subs.create(u, input("Spotify", 1_590, TODAY.minusDays(1), false, rev(u)))))
                .isInstanceOf(ApiException.class);   // renewal in the past
        long stale = rev(u) - 1;
        assertThatThrownBy(() -> inTx(() -> subs.create(u, input("Spotify", 1_590, null, false, stale))))
                .isInstanceOf(ApiException.class).hasMessageContaining("Refresh");
    }

    @Test
    void patchClearsTheDateOnlyWhenAsked() {
        UUID u = onboarded();
        UUID id = inTx(() -> subs.create(u, input("Cloud Storage", 1_200, TODAY.plusDays(18), false, rev(u))))
                .data().subscription().id();
        var renamed = inTx(() -> subs.update(u, id, new SubscriptionPatch(true, "Cloud Drive", false, null, false, null,
                false, null, false, null, null, rev(u))));
        assertThat(renamed.data().subscription().date()).isEqualTo(TODAY.plusDays(18));
        var cleared = inTx(() -> subs.update(u, id, new SubscriptionPatch(false, null, false, null, false, null,
                true, null, null, null, null, rev(u))));
        assertThat(cleared.data().subscription().date()).isNull();
        assertThat(cleared.data().subscription().name()).isEqualTo("Cloud Drive");
    }

    @Test
    void detectedPaymentsAreSuggestedOnceAndRememberedAfterResolving() {
        UUID u = onboarded();
        UUID first = pay(u, "Spotify Premium", 1_590, TODAY.minusDays(30));
        pay(u, "spotify  premium", 1_590, TODAY);
        UUID gym = pay(u, "Gym membership", 8_000, TODAY);
        // An ordinary expense (its own category; a Subscriptions category alone would now be suggested, phase A).
        inTx(() -> ledger.create(u, new RecordInput("Lunch", 1_250L, "Expense", "Food & Beverage", "Manual Entry",
                TODAY, "", null, null, rev(u))));

        var overview = inTx(() -> subs.overview(u));
        assertThat(overview.suggestions()).extracting(SubscriptionService.SuggestionView::id).containsExactly(first, gym);

        // Track the Spotify suggestion with reviewed details: one subscription, both payments resolved.
        var tracked = inTx(() -> subs.resolve(u, first, new SubscriptionService.ResolveRequest("track",
                input("Spotify Premium", 1_590, TODAY.plusDays(1), false, 0), rev(u))));
        assertThat(tracked.data().subscriptions().subscriptions()).extracting(SubscriptionService.SubscriptionView::name)
                .containsExactly("Spotify Premium");
        assertThat(tracked.data().subscriptions().suggestions()).extracting(SubscriptionService.SuggestionView::id)
                .containsExactly(gym);
        assertThat(tracked.data().subscriptions().upcomingIds()).hasSize(1);
        assertThat(tracked.data().subscriptions().monthlySen()).isEqualTo(1_590);

        // Dismiss the gym payment; it does not come back.
        inTx(() -> subs.resolve(u, gym, new SubscriptionService.ResolveRequest("dismiss", null, rev(u))));
        assertThat(inTx(() -> subs.overview(u)).suggestions()).isEmpty();

        // A new payment with the same name later is a new detection (RC6 behaviour).
        UUID next = pay(u, "Spotify Premium", 1_590, TODAY);
        assertThat(inTx(() -> subs.overview(u)).suggestions()).extracting(SubscriptionService.SuggestionView::id)
                .containsExactly(next);
        // Deleting that payment removes its suggestion but never the tracked subscription.
        inTx(() -> ledger.delete(u, next, rev(u)));
        var after = inTx(() -> subs.overview(u));
        assertThat(after.suggestions()).isEmpty();
        assertThat(after.subscriptions()).hasSize(1);
        // Bootstrap carries the same overview.
        assertThat(inTx(() -> bootstrap.snapshot(u)).subscriptions().activeCount()).isEqualTo(1);
    }

    @Test
    void resolveRejectsUnknownSuggestionsAndOtherUsers() {
        UUID u = onboarded();
        UUID other = onboarded();
        UUID payment = pay(u, "Netflix", 5_500, TODAY);
        assertThatThrownBy(() -> inTx(() -> subs.resolve(other, payment,
                new SubscriptionService.ResolveRequest("dismiss", null, rev(other)))))
                .isInstanceOf(ApiException.class).hasMessageContaining("not found");
        assertThatThrownBy(() -> inTx(() -> subs.resolve(u, payment,
                new SubscriptionService.ResolveRequest("track", null, rev(u)))))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> inTx(() -> subs.resolve(u, payment,
                new SubscriptionService.ResolveRequest("cancel", null, rev(u)))))
                .isInstanceOf(ApiException.class);
    }
}
