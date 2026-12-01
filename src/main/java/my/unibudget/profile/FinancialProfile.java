package my.unibudget.profile;

import java.time.LocalDate;
import java.util.UUID;
import my.unibudget.common.Money;

/**
 * The student's financial setup.
 *
 * @param openingBalance        cash available on {@code balanceAsOf}; the live balance is derived from this
 *                              plus confirmed transactions dated on or after that day
 * @param expectedMonthlyIncome shown for context only; expected income is never treated as current cash
 * @param essentialBudget       essential costs still to pay from {@code balanceAsOf}; confirmed expenses
 *                              marked essential reduce what remains
 * @param emergencyReserve      amount always held back from flexible spending
 */
public record FinancialProfile(
        UUID userId,
        String displayName,
        boolean onboardingComplete,
        Money openingBalance,
        LocalDate balanceAsOf,
        Money expectedMonthlyIncome,
        Money essentialBudget,
        Money emergencyReserve) {
}
