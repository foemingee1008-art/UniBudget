package my.unibudget.finance;

import my.unibudget.common.Money;
import my.unibudget.goal.Goal;

/**
 * A goal plus its derived figures.
 *
 * @param perDayToTarget sen per day to reach the target by its date, or null without a future date
 * @param daysLeft       days to the target date (negative if past), or null without a date
 */
public record GoalProgress(Goal goal, Money remaining, Money perDayToTarget, Long daysLeft) {
}
