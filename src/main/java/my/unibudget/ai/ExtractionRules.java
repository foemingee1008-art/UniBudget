package my.unibudget.ai;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import my.unibudget.common.ApiException;
import my.unibudget.ledger.Vocabulary;

/** Shared deterministic rules for voice and receipt extraction (Supplement 09 §10 and §13). */
final class ExtractionRules {

    private ExtractionRules() {
    }

    /** The category list the benchmarked prompts use (Supplement 09 §11). */
    static final List<String> BENCHMARK_CATEGORIES = List.of("Food & Beverage", "Transport", "Education", "Shopping",
            "Entertainment", "Subscriptions", "Utilities", "Health", "Transfer", "Other");

    /** Benchmark labels that are not RC6 categories: the user must choose (Uncategorised until then). */
    private static final Map<String, String> TO_RC6 = Map.of(
            "Food & Beverage", "Food & Beverage", "Transport", "Transport", "Education", "Education",
            "Shopping", "Shopping", "Entertainment", "Entertainment", "Subscriptions", "Subscriptions",
            "Other", "Other");

    /** RC6 category for a model label; anything unknown or unmapped (Utilities, Health, Transfer) is Uncategorised. */
    static String rc6Category(String modelCategory) {
        return modelCategory == null ? Vocabulary.UNCATEGORISED
                : TO_RC6.getOrDefault(modelCategory, Vocabulary.UNCATEGORISED);
    }

    /** A strict YYYY-MM-DD date, or null when it is missing, malformed or in the future. */
    static LocalDate pastDate(String value, LocalDate today) {
        if (value == null || !value.matches("\\d{4}-\\d{2}-\\d{2}")) {
            return null;
        }
        try {
            LocalDate d = LocalDate.parse(value);
            return d.isAfter(today) ? null : d;
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /**
     * True when a printed numeric date could also be read with day and month swapped and that other reading is a
     * recent past date (within 90 days). Example: the model read 02/12/2026 as 12 February, but 2 December is
     * also plausible (Supplement 09 fixture V01).
     */
    static boolean dayMonthAmbiguous(LocalDate d, LocalDate today) {
        if (d == null || d.getDayOfMonth() > 12 || d.getDayOfMonth() == d.getMonthValue()) {
            return false;
        }
        LocalDate swapped = LocalDate.of(d.getYear(), d.getDayOfMonth(), d.getMonthValue());
        return !swapped.isAfter(today) && !swapped.isBefore(today.minusDays(90));
    }

    /** A ledger-valid amount (1..99,999,999 sen), else null. */
    static Long ledgerAmount(Long sen) {
        return sen != null && sen > 0 && sen <= Vocabulary.MAX_LEDGER_SEN ? sen : null;
    }

    static String clip(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.codePointCount(0, s.length()) <= max ? s : s.substring(0, s.offsetByCodePoints(0, max)).strip();
    }

    static ApiException unavailable(String what) {
        return new ApiException(503, "AI_UNAVAILABLE",
                what + " is not available right now. Please enter the transaction manually.");
    }
}
