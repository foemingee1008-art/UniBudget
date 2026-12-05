package my.unibudget.ai;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import my.unibudget.ledger.LedgerRecord;
import my.unibudget.plans.PlanRepository.FinancialPlan;
import org.junit.jupiter.api.Test;

/** RC6 LocalCopilot port + the ILMU text guard (ILMU spec §04, Supplement 09 vectors). */
class CopilotTest {

    static final LocalDate TODAY = LocalDate.of(2026, 12, 3);

    static final FinancialPlan GOAL = new FinancialPlan(UUID.fromString("a0000000-0000-0000-0000-000000000000"),
            "Langkawi", "Short-term", 150_000, 0, 15_000, LocalDate.of(2027, 3, 1), true, 1, false);

    static CopilotFacts.Snapshot snapshot(List<LedgerRecord> records) {
        return new CopilotFacts.Snapshot(TODAY, 85_000, 53_000, 32_000, 2, records, List.of(GOAL), 100_000);
    }

    static LedgerRecord expense(long sen, LocalDate date) {
        return new LedgerRecord(UUID.randomUUID(), "confirmed", "Lunch", sen, "MYR", "Expense", "Food & Beverage",
                "Manual Entry", date, "", false, false, null, null, false, null, Instant.now(), Instant.now());
    }

    @Test
    void overviewUsesTheContractFigures() {
        CopilotFacts.Reply r = CopilotFacts.answer("How much is available?", "overview", "Home", snapshot(List.of()));
        assertThat(r.text()).contains("RM850.00").contains("RM530.00").contains("RM320.00");
        assertThat(r.metrics()).extracting(CopilotFacts.Metric::sen).containsExactly(85_000L, 32_000L, 53_000L);
        assertThat(r.links()).containsExactly("reports", "plans");
        assertThat(r.factual()).isTrue();
    }

    @Test
    void whatIfRm120MatchesSupplement09() {
        CopilotFacts.Reply r = CopilotFacts.answer("What if I spend RM120?", "overview", "Home", snapshot(List.of()));
        assertThat(r.topic()).isEqualTo("scenario");
        assertThat(r.metrics().get(0).sen()).isEqualTo(32_000);
        assertThat(r.metrics().get(1).sen()).isEqualTo(20_000);
        assertThat(r.text()).contains("No records are changed");
    }

    @Test
    void ambiguousOrNegativeAmountsAskForOneAmount() {
        for (String q : new String[] {"What if I spend RM120 or RM50?", "What if I spend RM-20?", "What if I spend?"}) {
            CopilotFacts.Reply r = CopilotFacts.answer(q, "overview", "Home", snapshot(List.of()));
            assertThat(r.text()).as(q).startsWith("Enter one amount in RM");
            assertThat(r.factual()).isFalse();
        }
    }

    @Test
    void mutationRequestsAreRefusedWithoutAi() {
        CopilotFacts.Reply r = CopilotFacts.answer("Please delete my last transaction", "overview", "Home", snapshot(List.of()));
        assertThat(r.text()).contains("cannot change your records");
        assertThat(r.factual()).isFalse();
        assertThat(CopilotFacts.answer("帮我删除这笔交易", "overview", "Home", snapshot(List.of())).text()).contains("不会修改记录");
    }

    @Test
    void languageFollowsTheQuestion() {
        assertThat(CopilotFacts.answer("Berapa baki saya?", "overview", "Home", snapshot(List.of())).text()).startsWith("Tunai direkodkan");
        assertThat(CopilotFacts.answer("我的余额是多少？", "overview", "Home", snapshot(List.of())).text()).startsWith("已记录现金为");
    }

    @Test
    void goalsAndForecastAndInbox() {
        CopilotFacts.Reply g = CopilotFacts.answer("How is my goal?", "goals", "Plans", snapshot(List.of()));
        assertThat(g.title()).isEqualTo("Langkawi");
        assertThat(g.metrics()).extracting(CopilotFacts.Metric::sen).containsExactly(15_000L, 150_000L, 32_000L);
        assertThat(CopilotFacts.answer("forecast please", "forecast", "Reports", snapshot(List.of())).factual()).isFalse();
        CopilotFacts.Reply f = CopilotFacts.answer("forecast please", "forecast", "Reports",
                snapshot(List.of(expense(7_000, TODAY.minusDays(6)))));
        assertThat(f.metrics()).extracting(CopilotFacts.Metric::sen).containsExactly(150_500L, 159_500L, 155_000L);
        assertThat(CopilotFacts.answer("any pending drafts?", "inbox", "Home", snapshot(List.of())).text()).startsWith("2 pending drafts");
    }

    @Test
    void aiTextWithOnlyComputedAmountsIsAccepted() {
        CopilotFacts.Reply local = CopilotFacts.answer("How much is available?", "overview", "Home", snapshot(List.of()));
        assertThat(CopilotService.valid("You have RM320.00 flexible after RM530.00 of planned funds.", local)).isTrue();
        assertThat(CopilotService.valid("Your cash is RM 850.00, so you are fine.", local)).isTrue();
    }

    @Test
    void aiTextWithInventedAmountsOrJunkIsRejected() {
        CopilotFacts.Reply local = CopilotFacts.answer("How much is available?", "overview", "Home", snapshot(List.of()));
        assertThat(CopilotService.valid("You can safely spend RM400.00 this week.", local)).isFalse();
        assertThat(CopilotService.valid("", local)).isFalse();
        assertThat(CopilotService.valid("{\"text\":\"hi\"}", local)).isFalse();
        assertThat(CopilotService.valid("See https://evil.example for tips", local)).isFalse();
        assertThat(CopilotService.valid("x".repeat(2001), local)).isFalse();
    }

    @Test
    void guidanceUsesScenarioImpactAndPreservesVerifiedMetrics() {
        var local = CopilotFacts.answer("What if I spend RM400?", "scenario", "Home", snapshot(List.of()));
        var guided = CopilotFacts.withGuidance(local, "What if I spend RM400?");
        assertThat(guided.text()).contains("fall short").contains("Compare a lower amount");
        assertThat(guided.metrics()).isEqualTo(local.metrics());
        assertThat(CopilotService.valid(guided.text(), local)).isTrue();
    }

    @Test
    void guidanceDoesNotOverrideMutationRefusal() {
        var local = CopilotFacts.answer("Delete my transaction", "overview", "Home", snapshot(List.of()));
        assertThat(CopilotFacts.withGuidance(local, "Delete my transaction")).isSameAs(local);
    }

    @Test
    void amountParsing() {
        assertThat(CopilotService.toSen("RM1,234.5")).isEqualTo(123_450);
        assertThat(CopilotService.toSen("−RM70.50")).isEqualTo(-7_050);
        assertThat(CopilotFacts.parseAmount("1,000,000")).isNull();   // RC6: whole ringgit above 999,999 rejected
        assertThat(CopilotFacts.rm(-7_050)).isEqualTo("−RM70.50");
    }
}
