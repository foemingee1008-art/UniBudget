package my.unibudget.api;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import my.unibudget.common.Money;
import my.unibudget.finance.DashboardService.DashboardView;
import my.unibudget.finance.FinancialSummary;
import my.unibudget.finance.GoalProgress;
import my.unibudget.goal.Goal;
import my.unibudget.draft.TransactionDraft;
import my.unibudget.transaction.EntryDetails;
import my.unibudget.transaction.EntrySource;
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

    /**
     * @param countsTowardBalance false when the entry is dated before the balance date: it is shown in history
     *                            but was already reflected in the balance the student entered
     */
    public record TransactionJson(
            UUID id,
            String name,
            MoneyJson amount,
            CodeLabel kind,
            int balanceSign,
            CodeLabel category,
            LocalDate occurredOn,
            boolean essential,
            CodeLabel source,
            boolean countsTowardBalance) {

        public static TransactionJson of(Transaction t, LocalDate balanceAsOf) {
            EntryDetails d = t.details();
            return new TransactionJson(t.id(), d.name(), MoneyJson.of(d.amount()), kindOf(d), d.kind().balanceSign(),
                    categoryOf(d), d.occurredOn(), d.essential(), sourceOf(t.source()),
                    !d.occurredOn().isBefore(balanceAsOf));
        }
    }

    /** An unconfirmed entry. Never included in any total until confirmed. */
    public record DraftJson(
            UUID id,
            UUID batchId,
            String name,
            MoneyJson amount,
            CodeLabel kind,
            int balanceSign,
            CodeLabel category,
            LocalDate occurredOn,
            boolean essential,
            CodeLabel source,
            boolean willCountTowardBalance) {

        public static DraftJson of(TransactionDraft t, LocalDate balanceAsOf) {
            EntryDetails d = t.details();
            return new DraftJson(t.id(), t.batchId(), d.name(), MoneyJson.of(d.amount()), kindOf(d),
                    d.kind().balanceSign(), categoryOf(d), d.occurredOn(), d.essential(), sourceOf(t.source()),
                    !d.occurredOn().isBefore(balanceAsOf));
        }
    }

    static CodeLabel kindOf(EntryDetails d) {
        return new CodeLabel(d.kind().dbValue(), d.kind().label());
    }

    static CodeLabel categoryOf(EntryDetails d) {
        return new CodeLabel(d.category().dbValue(), d.category().label());
    }

    static CodeLabel sourceOf(EntrySource s) {
        return new CodeLabel(s.dbValue(), s.label());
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
                    v.recentTransactions().stream().map(t -> TransactionJson.of(t, v.profile().balanceAsOf())).toList(),
                    v.pendingDraftCount());
        }
    }

    public record MeJson(UUID userId, String email, boolean onboarded) {
    }

    /** Result of turning text into drafts: which parser ran and any user-facing notes. */
    public record ParseResultJson(List<DraftJson> created, CodeLabel parser, List<String> notes) {
    }

    public record ConfirmResultJson(int confirmedCount, SummaryJson summary) {
    }

    public record OptionsJson(List<CodeLabel> categories, List<KindOption> kinds) {
    }

    public record KindOption(String code, String label, int balanceSign) {
    }
}
