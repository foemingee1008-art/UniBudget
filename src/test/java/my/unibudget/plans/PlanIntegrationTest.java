package my.unibudget.plans;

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
import my.unibudget.ledger.SummaryService;
import my.unibudget.support.TestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Contract v0.1 §07 / §11 plan vectors against the real test database. */
class PlanIntegrationTest {

    static final LocalDate TODAY = LocalDate.of(2026, 12, 3);

    TransactionTemplate tx;
    PlanService plans;
    OnboardingService onboarding;
    SummaryService summaries;
    RevisionGuard revisions;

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
        plans = new PlanService(planRepo, summaries, revisions, profiles);
        LedgerService ledger = new LedgerService(ledgerRepo, summaries, revisions, profiles, clock);
        BootstrapService bootstrap = new BootstrapService(new AccountService(jdbc), profiles, ledgerRepo, ledger, plans,
                summaries, revisions, JsonMapper.builder().build(), new my.unibudget.subscriptions.SubscriptionService(new my.unibudget.subscriptions.SubscriptionRepository(jdbc), summaries, revisions, profiles, clock), new my.unibudget.more.PreferenceService(jdbc));
        onboarding = new OnboardingService(profiles, planRepo, ledgerRepo, revisions, bootstrap,
                JsonMapper.builder().build(), clock);
    }

    <T> T inTx(Supplier<T> s) {
        return tx.execute(st -> s.get());
    }

    long rev(UUID u) {
        return revisions.current(u);
    }

    /** Cash 85,000; planned 53,000 = essentials 28,000 + reserve 10,000 + onboarding goal reserve 15,000. */
    UUID onboarded() {
        UUID u = TestDatabase.newAccount();
        inTx(() -> onboarding.complete(u, new OnboardingService.CompleteRequest("D", 85_000L, 0L, null, 28_000L,
                10_000L, "Langkawi", "Short-term", 150_000L, 15_000L, LocalDate.of(2027, 3, 1), List.of(), 0L)));
        return u;
    }

    UUID goal(UUID u) {
        return inTx(() -> plans.views(u)).getFirst().id();
    }

    @Test
    void allocationVectorReservesFromFlexibleWithoutTouchingCash() {
        UUID u = onboarded();
        UUID g = goal(u);
        PlanService.PlansResult r = inTx(() -> plans.allocate(u, g, 1_000L, rev(u))).data();
        assertThat(r.summary().balanceSen()).isEqualTo(85_000);
        assertThat(r.summary().flexibleSen()).isEqualTo(31_000);
        assertThat(r.plans().getFirst().reservedSen()).isEqualTo(16_000);
    }

    @Test
    void allocationAboveLimitIsRejectedAndChangesNothing() {
        UUID u = onboarded();
        UUID g = goal(u);
        assertThat(inTx(() -> plans.views(u)).getFirst().allocationLimitSen()).isEqualTo(32_000);
        assertThatThrownBy(() -> inTx(() -> plans.allocate(u, g, 32_001L, rev(u))))
                .extracting(e -> ((ApiException) e).code()).isEqualTo("ALLOCATION_LIMIT_EXCEEDED");
        assertThat(inTx(() -> summaries.summary(u)).flexibleSen()).isEqualTo(32_000);
    }

    @Test
    void onlyTheQueueLeaderCanReceiveFunds() {
        UUID u = onboarded();   // onboarding goal is pinned, so it leads
        inTx(() -> plans.create(u, new PlanService.PlanInput("Laptop", "Long-term", 300_000L, 0L,
                LocalDate.of(2027, 1, 1), false, rev(u))));
        PlanService.PlanView laptop = inTx(() -> plans.views(u)).stream().filter(p -> p.name().equals("Laptop")).findFirst().orElseThrow();
        assertThat(laptop.status()).isEqualTo("WAITING");
        assertThat(laptop.allocationLimitSen()).isZero();
        assertThatThrownBy(() -> inTx(() -> plans.allocate(u, laptop.id(), 100L, rev(u))))
                .extracting(e -> ((ApiException) e).code()).isEqualTo("ALLOCATION_LIMIT_EXCEEDED");
        // pausing the leader moves Laptop to the front
        inTx(() -> plans.priority(u, goal(u), "pause", rev(u)));
        PlanService.PlanView now = inTx(() -> plans.views(u)).stream().filter(p -> p.name().equals("Laptop")).findFirst().orElseThrow();
        assertThat(now.status()).isEqualTo("FUNDING_NEXT");
        // a paused plan's reservation still counts as planned (RC6 goalSen sums all plans)
        assertThat(inTx(() -> summaries.summary(u)).plannedSen()).isEqualTo(53_000);
    }

    @Test
    void pinningSameTermTakesOverAndKeepsOnePinPerTerm() {
        UUID u = onboarded();
        inTx(() -> plans.create(u, new PlanService.PlanInput("Concert", "Short-term", 20_000L, 0L,
                LocalDate.of(2027, 2, 1), true, rev(u))));
        List<PlanService.PlanView> all = inTx(() -> plans.views(u));
        assertThat(all.stream().filter(p -> p.pinned() && p.term().equals("Short-term"))).hasSize(1);
        assertThat(all.getFirst().name()).isEqualTo("Concert");
        assertThat(all.getFirst().rank()).isEqualTo(1);   // took over the onboarding goal's rank
    }

    @Test
    void releaseAndDeleteReturnFundsWithoutCashMovement() {
        UUID u = onboarded();
        UUID g = goal(u);
        assertThat(inTx(() -> plans.release(u, g, rev(u))).data().summary().flexibleSen()).isEqualTo(47_000);
        inTx(() -> plans.allocate(u, g, 5_000L, rev(u)));
        PlanService.RemovedResult r = inTx(() -> plans.delete(u, g, rev(u))).data();
        assertThat(r.summary().balanceSen()).isEqualTo(85_000);
        assertThat(r.summary().plannedSen()).isEqualTo(38_000);
        assertThat(r.plans()).isEmpty();
    }

    @Test
    void savedFundsCannotExceedTargetAndDateIsRequired() {
        UUID u = onboarded();
        UUID g = goal(u);
        assertThatThrownBy(() -> inTx(() -> plans.update(u, g, new PlanService.PlanInput(null, null, 20_000L,
                10_000L, null, null, rev(u)))))   // prior 10,000 + reserved 15,000 > 20,000
                .extracting(e -> ((ApiException) e).code()).isEqualTo("VALIDATION_FAILED");
        assertThatThrownBy(() -> inTx(() -> plans.create(u, new PlanService.PlanInput("No date", "Short-term",
                1_000L, 0L, null, false, rev(u)))))
                .extracting(e -> ((ApiException) e).code()).isEqualTo("VALIDATION_FAILED");
    }

    @Test
    void otherAccountsPlansAreNotFoundAndStaleRevisionIsRejected() {
        UUID a = onboarded();
        UUID b = onboarded();
        UUID aGoal = goal(a);
        assertThatThrownBy(() -> inTx(() -> plans.release(b, aGoal, rev(b))))
                .extracting(e -> ((ApiException) e).status()).isEqualTo(404);
        long stale = rev(a) - 1;
        assertThatThrownBy(() -> inTx(() -> plans.allocate(a, aGoal, 100L, stale)))
                .extracting(e -> ((ApiException) e).code()).isEqualTo("STALE_REVISION");
    }
}
