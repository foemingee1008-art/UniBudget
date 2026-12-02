package my.unibudget.api;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import my.unibudget.common.Money;
import my.unibudget.finance.DashboardService.DashboardView;
import my.unibudget.finance.FinancialSummary;
import my.unibudget.finance.GoalProgress;
import my.unibudget.goal.Goal;
import my.unibudget.transaction.EntryDetails;
import my.unibudget.transaction.Transaction;

/**
 * JSON shapes returned to the frontend. Money is always {@code {"sen": 1250, "formatted": "RM12.50"}}: use
 * {@code sen} for any logic and {@code formatted} for display. Clients never do money arithmetic.
 */
public final class JsonViews {

    private JsonViews() {
    }

    public record MoneyJson(long sen, String formatted) {
        public static MoneyJson of(Money m) {
            return m == null ? null : new MoneyJson(m.sen(), m.format());
        }
    }

    public record CodeLabel(String code, String label) {
    }

    public record SummaryJson(
            MoneyJson currentBalance,
            MoneyJson plannedFunds,
            MoneyJson flexibleBalance,
            boolean flexibleIsNegative,
            Breakdown breakdown,
            MoneyJson expectedMonthlyIncome,
            LocalDate balanceAsOf) {

        public record Breakdown(
                MoneyJson essentialBudget,
                MoneyJson essentialSpent,
                MoneyJson remainingEssential,
                MoneyJson emergencyReserve,
                MoneyJson activeGoalReserved) {
        }

        public static SummaryJson of(FinancialSummary s, LocalDate balanceAsOf) {
            return new SummaryJson(
                    MoneyJson.of(s.currentBalance()),
                    MoneyJson.of(s.plannedFunds()),
                    MoneyJson.of(s.flexibleBalance()),
                    s.flexibleBalance().isNegative(),
                    new Breakdown(
                            MoneyJson.of(s.essentialBudget()),
                            MoneyJson.of(s.essentialSpent()),
                            MoneyJson.of(s.remainingEssential()),
                            MoneyJson.of(s.emergencyReserve()),
                            MoneyJson.of(s.activeGoalReserved())),
                    MoneyJson.of(s.expectedMonthlyIncome()),
                    balanceAsOf);
        }
    }

    public record GoalJson(
            UUID id,
            String name,
            String status,
            MoneyJson target,
            MoneyJson reserved,
            MoneyJson remaining,
            int progressPercent,
            LocalDate targetDate,
            Long daysLeft,
            MoneyJson perDayToTarget) {

        public static GoalJson of(GoalProgress p) {
            Goal g = p.goal();
            return new GoalJson(g.id(), g.name(), g.status().dbValue(), MoneyJson.of(g.target()),
                    MoneyJson.of(g.reserved()), MoneyJson.of(p.remaining()), g.progressPercent(), g.targetDate(),
                    p.daysLeft(), MoneyJson.of(p.perDayToTarget()));
        }
    }

    public record TransactionJson(
            UUID id,
            String name,
            MoneyJson amount,
            CodeLabel kind,
            int balanceSign,
            CodeLabel category,
            LocalDate occurredOn,
            boolean essential,
            CodeLabel source) {

        public static TransactionJson of(Transaction t) {
            EntryDetails d = t.details();
            return new TransactionJson(t.id(), d.name(), MoneyJson.of(d.amount()),
                    new CodeLabel(d.kind().dbValue(), d.kind().label()), d.kind().balanceSign(),
                    new CodeLabel(d.category().dbValue(), d.category().label()), d.occurredOn(), d.essential(),
                    new CodeLabel(t.source().dbValue(), t.source().label()));
        }
    }

    public record DashboardJson(
            String displayName,
            SummaryJson summary,
            List<GoalJson> goals,
            List<TransactionJson> recentTransactions,
            int pendingDraftCount) {

        public static DashboardJson of(DashboardView v) {
            return new DashboardJson(
                    v.profile().displayName(),
                    SummaryJson.of(v.summary(), v.profile().balanceAsOf()),
                    v.goals().stream().map(GoalJson::of).toList(),
                    v.recentTransactions().stream().map(TransactionJson::of).toList(),
                    v.pendingDraftCount());
        }
    }

    public record MeJson(UUID userId, String email, boolean onboarded) {
    }
}
