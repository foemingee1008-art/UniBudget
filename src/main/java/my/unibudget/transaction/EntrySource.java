package my.unibudget.transaction;

import java.util.Locale;

/** How an entry was created. Shown in the UI so AI-extracted entries are never passed off as manual. */
public enum EntrySource {
    MANUAL("Entered manually"),
    TEXT_AI("Extracted by ILMU from your text"),
    TEXT_RULES("Extracted by the basic text parser");

    private final String label;

    EntrySource(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    public String dbValue() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static EntrySource fromDb(String value) {
        return valueOf(value.toUpperCase(Locale.ROOT));
    }
}
