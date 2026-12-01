package my.unibudget.transaction;

import java.util.Locale;

/**
 * What a transaction does to the current balance. This is the single place the balance rule lives.
 *
 * <p>Transfers and e-wallet top-ups move money between the student's own accounts, so in the MVP they
 * are recorded for reference only and never change the balance (only one side of them is modelled).
 */
public enum TransactionKind {
    EXPENSE("Expense", -1),
    INCOME("Income", +1),
    REFUND("Refund", +1),
    TRANSFER("Transfer (no balance change)", 0),
    TOP_UP("Top-up (no balance change)", 0);

    private final String label;
    private final int balanceSign;

    TransactionKind(String label, int balanceSign) {
        this.label = label;
        this.balanceSign = balanceSign;
    }

    public String label() {
        return label;
    }

    /** -1 lowers the balance, +1 raises it, 0 leaves it unchanged. */
    public int balanceSign() {
        return balanceSign;
    }

    public String dbValue() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static TransactionKind fromDb(String value) {
        return valueOf(value.toUpperCase(Locale.ROOT));
    }
}
