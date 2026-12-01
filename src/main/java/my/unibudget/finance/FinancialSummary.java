package my.unibudget.finance;

import my.unibudget.common.Money;

/**
 * The dashboard numbers. Produced only by {@link FinanceCalculator}.
 *
 * <pre>
 * plannedFunds    = remainingEssential + emergencyReserve + activeGoalReserved
 * flexibleBalance = currentBalance - plannedFunds      (may be negative)
 * </pre>
 *
 * @param expectedMonthlyIncome context only — never added to the balance
 */
public record FinancialSummary(
        Money currentBalance,
        Money essentialBudget,
        Money essentialSpent,
        Money remainingEssential,
        Money emergencyReserve,
        Money activeGoalReserved,
        Money plannedFunds,
        Money flexibleBalance,
        Money expectedMonthlyIncome) {
}
