package my.unibudget.finance;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.Optional;
import my.unibudget.common.Money;
import my.unibudget.goal.Goal;
import my.unibudget.profile.FinancialProfile;
import my.unibudget.transaction.EntryDetails;
import my.unibudget.transaction.Transaction;
import my.unibudget.transaction.TransactionKind;

/**
 * The only place UniBudget calculates money. Pure functions over integer sen: no I/O, no AI, no state,
 * so every rule here is covered by plain unit tests.
 *
 * <ul>
 *   <li>Only confirmed transactions dated on or after {@code profile.balanceAsOf} change the balance;
 *       older ones are already reflected in the opening balance.</li>
 *   <li>Transfers and top-ups do not change the balance (see {@link TransactionKind}).</li>
 *   <li>Confirmed expenses marked essential reduce the remaining essential budget (never below zero),
 *       so paying rent is not counted both as spent and as still reserved.</li>
 *   <li>Only ACTIVE goals reserve funds. Expected income is never counted as cash.</li>
 *   <li>A negative flexible balance is valid and is returned as-is.</li>
 * </ul>
 */
public final class FinanceCalculator {

    private FinanceCalculator() {
    }

    public static FinancialSummary summarize(FinancialProfile profile,
                                             Collection<Transaction> confirmed,
                                             Collection<Goal> goals) {
        Money balance = profile.openingBalance();
        Money essentialSpent = Money.ZERO;
        for (Transaction t : confirmed) {
            EntryDetails d = t.details();
            if (d.occurredOn().isBefore(profile.balanceAsOf())) {
                continue;
            }
            balance = balance.plus(d.balanceEffect());
            if (d.essential() && d.kind() == TransactionKind.EXPENSE) {
                essentialSpent = essentialSpent.plus(d.amount());
            }
        }

        Money remainingEssential = Money.max(Money.ZERO, profile.essentialBudget().minus(essentialSpent));
        Money goalsReserved = goals.stream()
                .filter(Goal::isActive)
                .map(Goal::reserved)
                .reduce(Money.ZERO, Money::plus);
        Money planned = remainingEssential.plus(profile.emergencyReserve()).plus(goalsReserved);

        return new FinancialSummary(
                balance,
                profile.essentialBudget(),
                essentialSpent,
                remainingEssential,
                profile.emergencyReserve(),
                goalsReserved,
                planned,
                balance.minus(planned),
                profile.expectedMonthlyIncome());
    }

    /**
     * How much to set aside per day to reach a goal by its target date: the remaining amount divided by the
     * days left, rounded UP to the next sen so following it always reaches the target.
     *
     * @return empty when the goal has no target date, or the date is today or already past
     */
    public static Optional<Money> perDayToTarget(Goal goal, LocalDate today) {
        if (goal.targetDate() == null) {
            return Optional.empty();
        }
        long days = ChronoUnit.DAYS.between(today, goal.targetDate());
        if (days < 1) {
            return Optional.empty();
        }
        long remaining = goal.target().minus(goal.reserved()).sen();
        if (remaining <= 0) {
            return Optional.of(Money.ZERO);
        }
        return Optional.of(Money.ofSen(Math.ceilDiv(remaining, days)));
    }

    /** Days from {@code today} to the goal's target date (negative if past), or empty without a date. */
    public static Optional<Long> daysLeft(Goal goal, LocalDate today) {
        return Optional.ofNullable(goal.targetDate()).map(d -> ChronoUnit.DAYS.between(today, d));
    }

    /** Read-only projection of buying {@code item} for {@code price}. */
    public static WhatIfResult whatIf(FinancialSummary summary, String item, Money price) {
        if (!price.isPositive()) {
            throw new IllegalArgumentException("price must be positive");
        }
        Money flexibleAfter = summary.flexibleBalance().minus(price);
        Money shortfall = flexibleAfter.isNegative() ? flexibleAfter.negate() : Money.ZERO;
        // If the flexible balance was already negative, only the new purchase counts as shortfall.
        if (summary.flexibleBalance().isNegative()) {
            shortfall = price;
        }
        return new WhatIfResult(item, price, summary, summary.currentBalance().minus(price), flexibleAfter, shortfall);
    }
}
