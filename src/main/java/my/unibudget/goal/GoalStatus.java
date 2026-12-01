package my.unibudget.goal;

import java.util.Locale;

/** Only ACTIVE goals hold reserved funds out of the flexible balance. */
public enum GoalStatus {
    ACTIVE,
    PAUSED;

    public String dbValue() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static GoalStatus fromDb(String value) {
        return valueOf(value.toUpperCase(Locale.ROOT));
    }
}
