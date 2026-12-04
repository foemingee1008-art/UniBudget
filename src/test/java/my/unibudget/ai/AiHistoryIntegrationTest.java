package my.unibudget.ai;

import static org.assertj.core.api.Assertions.assertThat;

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
import my.unibudget.config.AppProperties;
import my.unibudget.consistency.RevisionGuard;
import my.unibudget.ledger.LedgerRepository;
import my.unibudget.ledger.LedgerService;
import my.unibudget.ledger.SummaryService;
import my.unibudget.more.PreferenceService;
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

/** Copilot history: 30-day retention, owner-only access, feedback, and no effect on the financial revision. */
class AiHistoryIntegrationTest {

    static final LocalDate TODAY = LocalDate.of(2026, 12, 3);

    JdbcClient jdbc;
    TransactionTemplate tx;
    RevisionGuard revisions;
    CopilotService copilot;
    AiHistoryRepository history;
    OnboardingService onboarding;

    @BeforeEach
    void wire() {
        jdbc = TestDatabase.jdbc();
        tx = TestDatabase.tx();
        JsonMapper json = JsonMapper.builder().build();
        Clock clock = Clock.fixed(TODAY.atStartOfDay(ZoneOffset.ofHours(8)).toInstant(), ZoneId.of("Asia/Kuala_Lumpur"));
        ProfileRepository profiles = new ProfileRepository(jdbc, new AppProperties(ZoneId.of("Asia/Kuala_Lumpur"), null, null));
        LedgerRepository ledgerRepo = new LedgerRepository(jdbc);
        revisions = new RevisionGuard(jdbc);
        SummaryService summaries = new SummaryService(jdbc, clock);
        PlanRepository planRepo = new PlanRepository(jdbc);
        SubscriptionRepository subsRepo = new SubscriptionRepository(jdbc);
        BootstrapService bootstrap = new BootstrapService(new AccountService(jdbc), profiles, ledgerRepo,
                new LedgerService(ledgerRepo, summaries, revisions, profiles, clock),
                new PlanService(planRepo, summaries, revisions, profiles), summaries, revisions, json,
                new SubscriptionService(subsRepo, summaries, revisions, profiles, clock), new PreferenceService(jdbc));
        onboarding = new OnboardingService(profiles, planRepo, ledgerRepo, revisions, bootstrap, json, clock);
        history = new AiHistoryRepository(jdbc, json);
        FakeAi offline = new FakeAi("");
        offline.enabled = false;
        copilot = new CopilotService(offline, summaries, ledgerRepo, planRepo, profiles, revisions, json, clock,
                subsRepo, history);
    }

    <T> T inTx(Supplier<T> s) {
        return tx.execute(st -> s.get());
    }

    UUID onboarded() {
        UUID u = TestDatabase.newAccount();
        inTx(() -> onboarding.complete(u, new OnboardingService.CompleteRequest("D", 85_000L, 0L, null, 28_000L,
                10_000L, "Langkawi", "Short-term", 150_000L, 15_000L, LocalDate.of(2027, 3, 1), List.of(), 0L)));
        return u;
    }

    CopilotService.CopilotReply ask(UUID u, String q, String conversationId) {
        return inTx(() -> copilot.answer(u, q, "overview", "Home", conversationId, "req")).data();
    }

    @Test
    void answersAreSavedPerConversationWithoutTouchingTheRevision() {
        UUID u = onboarded();
        long revision = revisions.current(u);
        var first = ask(u, "How much is available?", null);
        assertThat(first.conversationId()).isNotNull();
        assertThat(first.turnId()).isNotNull();
        var second = ask(u, "What if I spend RM120?", first.conversationId());
        assertThat(second.conversationId()).isEqualTo(first.conversationId());
        var other = ask(u, "x".repeat(80), "not-a-real-id");
        assertThat(other.conversationId()).isNotEqualTo(first.conversationId());
        assertThat(revisions.current(u)).isEqualTo(revision);

        var list = history.list(u, 0, 10);
        assertThat(list).hasSize(2);
        assertThat(list.get(0).title()).hasSize(71).endsWith("…");
        var conv = list.stream().filter(c -> c.id().toString().equals(first.conversationId())).findFirst().orElseThrow();
        assertThat(conv.title()).isEqualTo("How much is available?");
        assertThat(conv.turns()).extracting(AiHistoryRepository.TurnView::question)
                .containsExactly("How much is available?", "What if I spend RM120?");
        assertThat(conv.turns().get(1).reply().path("metrics").get(1).path("sen").asLong()).isEqualTo(20_000);

        // Feedback, and owner-only access.
        UUID convId = UUID.fromString(first.conversationId());
        assertThat(history.setHelpful(u, convId, first.turnId(), true)).isTrue();
        UUID stranger = onboarded();
        assertThat(history.setHelpful(stranger, convId, first.turnId(), false)).isFalse();
        assertThat(history.list(stranger, 0, 10)).isEmpty();
        assertThat(history.delete(stranger, convId)).isFalse();
        // A stranger cannot continue someone else's conversation either.
        assertThat(ask(stranger, "Hi", first.conversationId()).conversationId()).isNotEqualTo(first.conversationId());

        assertThat(history.delete(u, convId)).isTrue();
        assertThat(history.list(u, 0, 10)).hasSize(1);
    }

    @Test
    void conversationsExpireAfter30Days() {
        UUID u = onboarded();
        var old = ask(u, "Old question", null);
        var fresh = ask(u, "New question", null);
        jdbc.sql("update ai_conversations set updated_at = now() - interval '31 days' where id = :id")
                .param("id", UUID.fromString(old.conversationId())).update();
        assertThat(history.list(u, 0, 10)).extracting(AiHistoryRepository.ConversationView::title)
                .containsExactly("New question");
        assertThat(ask(u, "Continue?", old.conversationId()).conversationId()).isNotEqualTo(old.conversationId());
        history.purgeExpired();
        assertThat(jdbc.sql("select count(*) from ai_conversations where id = :id")
                .param("id", UUID.fromString(old.conversationId())).query(Integer.class).single()).isZero();
        assertThat(fresh.conversationId()).isNotNull();
    }
}
