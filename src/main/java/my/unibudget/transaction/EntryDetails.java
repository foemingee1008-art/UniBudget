package my.unibudget.transaction;

import java.time.LocalDate;
import java.util.Objects;
import my.unibudget.common.Money;

/**
 * The user-editable fields of a transaction or draft. Validated on construction so an invalid entry
 * can never reach the database.
 *
 * @param essential true when this expense pays for something counted in the essential budget (rent,
 *                  bills, transport to class); it then reduces the remaining essentials instead of
 *                  being double-counted
 */
public record EntryDetails(
        String name,
        Money amount,
        Category category,
        TransactionKind kind,
        LocalDate occurredOn,
        boolean essential) {

    public static final int MAX_NAME_LENGTH = 80;

    public EntryDetails {
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(category, "category");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(occurredOn, "occurredOn");
        name = name == null ? "" : name.strip();
        if (name.isEmpty() || name.length() > MAX_NAME_LENGTH) {
            throw new IllegalArgumentException("Name must be 1-" + MAX_NAME_LENGTH + " characters");
        }
        if (!amount.isPositive()) {
            throw new IllegalArgumentException("Amount must be more than RM0.00");
        }
        // Only expenses can be essential spending.
        essential = essential && kind == TransactionKind.EXPENSE;
    }

    /** Signed effect on the current balance. */
    public Money balanceEffect() {
        return amount.times(kind.balanceSign());
    }
}
