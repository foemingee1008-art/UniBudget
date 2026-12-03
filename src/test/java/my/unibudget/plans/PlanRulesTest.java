package my.unibudget.plans;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import my.unibudget.plans.PlanRepository.FinancialPlan;
import org.junit.jupiter.api.Test;

/** RC6 PlanningStore rules: queue order, status, allocation limit, pin and makeFirst. */
class PlanRulesTest {

    static FinancialPlan plan(String id, String term, long target, long prior, long reserved, LocalDate date,
                              boolean pinned, int rank, boolean paused) {
        return new FinancialPlan(UUID.fromString(id), "P" + id.charAt(0), term, target, prior, reserved, date, pinned,
                rank, paused);
    }

    static final LocalDate MAR = LocalDate.of(2027, 3, 1);
    static final LocalDate JUN = LocalDate.of(2027, 6, 1);

    final FinancialPlan a = plan("a0000000-0000-0000-0000-000000000000", "Short-term", 150_000, 0, 15_000, JUN, false, 0, false);
    final FinancialPlan b = plan("b0000000-0000-0000-0000-000000000000", "Short-term", 50_000, 0, 0, MAR, false, 0, false);
    final FinancialPlan pinnedLong = plan("c0000000-0000-0000-0000-000000000000", "Long-term", 500_000, 0, 0, null, true, 1, false);
    final FinancialPlan paused = plan("d0000000-0000-0000-0000-000000000000", "Short-term", 10_000, 0, 0, MAR, false, 0, true);
    final FinancialPlan done = plan("e0000000-0000-0000-0000-000000000000", "Short-term", 10_000, 4_000, 6_000, MAR, false, 0, false);

    @Test
    void derivedValues() {
        assertThat(PlanRules.saved(done)).isEqualTo(10_000);
        assertThat(PlanRules.done(done)).isTrue();
        assertThat(PlanRules.remaining(a)).isEqualTo(135_000);
        assertThat(PlanRules.percent(a)).isEqualTo(10);
    }

    @Test
    void queueExcludesPausedAndDoneAndPutsPinnedFirstThenEarliestDate() {
        List<FinancialPlan> all = List.of(a, b, pinnedLong, paused, done);
        assertThat(PlanRules.queue(all)).extracting(FinancialPlan::id)
                .containsExactly(pinnedLong.id(), b.id(), a.id());
        assertThat(PlanRules.status(pinnedLong, all)).isEqualTo("FUNDING_NEXT");
        assertThat(PlanRules.status(b, all)).isEqualTo("WAITING");
        assertThat(PlanRules.status(paused, all)).isEqualTo("PAUSED");
        assertThat(PlanRules.status(done, all)).isEqualTo("COMPLETED");
        assertThat(PlanRules.rankOf(paused, all)).isZero();
    }

    @Test
    void onlyTheQueueLeaderCanReceiveFundsUpToRemainingAndFlexible() {
        List<FinancialPlan> all = List.of(a, b);
        assertThat(PlanRules.allocationLimit(b, all, 32_000)).isEqualTo(32_000);   // leader (earlier date)
        assertThat(PlanRules.allocationLimit(b, all, 100_000)).isEqualTo(50_000);  // capped by remaining
        assertThat(PlanRules.allocationLimit(b, all, -500)).isZero();              // negative flexible
        assertThat(PlanRules.allocationLimit(a, all, 32_000)).isZero();            // not the leader
    }

    @Test
    void pinningTakesOverTheRankOfThePinnedPlanOfTheSameTerm() {
        FinancialPlan pinnedShort = plan("f0000000-0000-0000-0000-000000000000", "Short-term", 1_000, 0, 0, MAR, true, 3, false);
        List<PlanRules.PinChange> changes = PlanRules.pin(a, true, List.of(a, pinnedShort, pinnedLong));
        assertThat(changes).containsExactly(
                new PlanRules.PinChange(pinnedShort.id(), false, 0),
                new PlanRules.PinChange(a.id(), true, 3));
        // no same-term pinned plan: max rank + 1
        assertThat(PlanRules.pin(b, true, List.of(b, pinnedLong)))
                .containsExactly(new PlanRules.PinChange(b.id(), true, 2));
        assertThat(PlanRules.pin(pinnedLong, false, List.of(pinnedLong)))
                .containsExactly(new PlanRules.PinChange(pinnedLong.id(), false, 0));
    }

    @Test
    void makeFirstReranksPinnedPlans() {
        FinancialPlan second = plan("f0000000-0000-0000-0000-000000000000", "Short-term", 1_000, 0, 0, MAR, true, 2, false);
        assertThat(PlanRules.makeFirst(second, List.of(pinnedLong, second))).containsExactly(
                new PlanRules.PinChange(second.id(), true, 1),
                new PlanRules.PinChange(pinnedLong.id(), true, 2));
        assertThat(PlanRules.makeFirst(a, List.of(a, pinnedLong))).isEmpty();   // not pinned: no-op
    }
}
