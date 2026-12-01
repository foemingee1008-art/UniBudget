package my.unibudget.finance;

import my.unibudget.common.Money;

/**
 * Outcome of a hypothetical purchase. Nothing here is persisted.
 *
 * @param shortfall how far the purchase goes beyond the flexible balance (zero if it fits)
 */
public record WhatIfResult(
        String item,
        Money price,
        FinancialSummary before,
        Money balanceAfter,
        Money flexibleAfter,
        Money shortfall) {

    public boolean fitsFlexible() {
        return !flexibleAfter.isNegative();
    }
}
