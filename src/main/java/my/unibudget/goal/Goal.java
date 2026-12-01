package my.unibudget.goal;

import java.time.LocalDate;
import java.util.UUID;
import my.unibudget.common.Money;

/**
 * A savings goal. {@code reserved} is money the student has set aside from current funds; it is not
 * spent, but while the goal is ACTIVE it is excluded from the flexible balance. Reserving more than the
 * flexible balance is allowed and simply makes the flexible balance negative.
 */
public record Goal(
        UUID id,
        UUID userId,
        String name,
        Money target,
        Money reserved,
        LocalDate targetDate,
        GoalStatus status) {

    public boolean isActive() {
        return status == GoalStatus.ACTIVE;
    }

    /** Whole-number progress percentage, capped at 100. */
    public int progressPercent() {
        return (int) Math.min(100, reserved.sen() * 100 / target.sen());
    }
}
