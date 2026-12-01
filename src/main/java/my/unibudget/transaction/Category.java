package my.unibudget.transaction;

import java.util.Locale;
import java.util.Optional;

/** Fixed category list shared by manual entry, the parsers and the AI prompt. */
public enum Category {
    FOOD_AND_BEVERAGE("Food & Beverage"),
    TRANSPORT("Transport"),
    HOUSING_AND_BILLS("Housing & Bills"),
    EDUCATION("Education"),
    SHOPPING("Shopping"),
    HEALTH("Health"),
    ENTERTAINMENT("Entertainment"),
    INCOME("Income"),
    TRANSFER("Transfer"),
    UNCATEGORIZED("Uncategorized");

    private final String label;

    Category(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    public String dbValue() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static Category fromDb(String value) {
        return valueOf(value.toUpperCase(Locale.ROOT));
    }

    /** Matches either the enum name or the display label, case-insensitively. Used for AI output. */
    public static Optional<Category> fromLabel(String text) {
        if (text == null) {
            return Optional.empty();
        }
        String t = text.strip();
        for (Category c : values()) {
            if (c.label.equalsIgnoreCase(t) || c.name().equalsIgnoreCase(t)) {
                return Optional.of(c);
            }
        }
        return Optional.empty();
    }
}
