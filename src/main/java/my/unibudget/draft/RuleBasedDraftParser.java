package my.unibudget.draft;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import my.unibudget.common.Money;
import my.unibudget.transaction.Category;
import my.unibudget.transaction.EntryDetails;
import my.unibudget.transaction.EntrySource;
import my.unibudget.transaction.TransactionKind;
import org.springframework.stereotype.Component;

/**
 * Deterministic fallback for "Lunch RM12.50, dinner RM20, Grab RM8". Splits on commas, semicolons,
 * new lines and " and "; each part needs exactly one amount. Labelled in the UI as the basic parser.
 */
@Component
public class RuleBasedDraftParser {

    static final int MAX_ENTRIES = 20;

    private static final Pattern SPLIT = Pattern.compile("[,;\\n]+|\\s+(?:and|dan|&)\\s+", Pattern.CASE_INSENSITIVE);
    private static final Pattern AMOUNT =
            Pattern.compile("(?i)(?:\\bRM\\s*|(?<![\\w.]))(\\d{1,7}(?:\\.\\d{1,2})?)(?!\\d)(?:\\s*(?:RM|ringgit)\\b)?");

    /** Keyword → category. Checked in order; first hit wins. */
    private static final Map<String, Category> KEYWORDS = new java.util.LinkedHashMap<>();

    static {
        for (String k : List.of("breakfast", "lunch", "dinner", "supper", "makan", "nasi", "mee", "roti", "kopi",
                "coffee", "teh", "cafe", "food", "mamak", "grabfood", "foodpanda", "drink", "boba", "snack")) {
            KEYWORDS.put(k, Category.FOOD_AND_BEVERAGE);
        }
        for (String k : List.of("grab", "lrt", "mrt", "bus", "taxi", "petrol", "minyak", "parking", "train",
                "ktm", "toll", "transport", "e-hailing")) {
            KEYWORDS.put(k, Category.TRANSPORT);
        }
        for (String k : List.of("rent", "sewa", "bill", "bil", "electric", "water", "wifi", "internet",
                "phone", "hostel")) {
            KEYWORDS.put(k, Category.HOUSING_AND_BILLS);
        }
        for (String k : List.of("book", "buku", "tuition", "fee", "yuran", "printing", "print", "stationery",
                "course")) {
            KEYWORDS.put(k, Category.EDUCATION);
        }
        for (String k : List.of("clinic", "klinik", "pharmacy", "medicine", "ubat", "doctor")) {
            KEYWORDS.put(k, Category.HEALTH);
        }
        for (String k : List.of("movie", "wayang", "concert", "game", "netflix", "spotify", "karaoke")) {
            KEYWORDS.put(k, Category.ENTERTAINMENT);
        }
        for (String k : List.of("shopee", "lazada", "shirt", "shoes", "baju", "kasut", "clothes")) {
            KEYWORDS.put(k, Category.SHOPPING);
        }
    }

    private static final Pattern INCOME_WORDS =
            Pattern.compile("(?i)\\b(salary|gaji|allowance|elaun|ptptn|scholarship|biasiswa|received|income|paid me)\\b");
    private static final Pattern REFUND_WORDS = Pattern.compile("(?i)\\b(refund|bayar balik)\\b");
    private static final Pattern TOP_UP_WORDS = Pattern.compile("(?i)\\b(top[ -]?up|reload)\\b");

    public ParseOutcome parse(String text, LocalDate today) {
        List<EntryDetails> entries = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return new ParseOutcome(entries, EntrySource.TEXT_RULES, List.of("Type at least one item with an amount."));
        }
        for (String part : SPLIT.split(text)) {
            String segment = part.strip();
            if (segment.isEmpty()) {
                continue;
            }
            if (entries.size() >= MAX_ENTRIES) {
                notes.add("Only the first " + MAX_ENTRIES + " items were read.");
                break;
            }
            Matcher m = AMOUNT.matcher(segment);
            if (!m.find()) {
                notes.add("No amount found in \"" + shorten(segment) + "\" — add it manually if needed.");
                continue;
            }
            Money amount = Money.parse(m.group(1));
            if (m.find()) {
                notes.add("More than one amount in \"" + shorten(segment) + "\" — please check it.");
            }
            if (!amount.isPositive()) {
                notes.add("Skipped a zero amount in \"" + shorten(segment) + "\".");
                continue;
            }
            String name = AMOUNT.matcher(segment).replaceAll(" ").replaceAll("\\s+", " ").strip();
            if (name.isEmpty()) {
                name = "Item";
            }
            if (name.length() > EntryDetails.MAX_NAME_LENGTH) {
                name = name.substring(0, EntryDetails.MAX_NAME_LENGTH);
            }
            TransactionKind kind = kindOf(segment);
            Category category = kind == TransactionKind.EXPENSE ? categoryOf(segment)
                    : kind == TransactionKind.TOP_UP ? Category.TRANSFER : Category.INCOME;
            entries.add(new EntryDetails(capitalise(name), amount, category, kind, today,
                    category == Category.HOUSING_AND_BILLS));
        }
        return new ParseOutcome(entries, EntrySource.TEXT_RULES, notes);
    }

    static Category categoryOf(String segment) {
        String lower = segment.toLowerCase(Locale.ROOT);
        for (Map.Entry<String, Category> e : KEYWORDS.entrySet()) {
            if (Pattern.compile("\\b" + Pattern.quote(e.getKey()) + "\\b").matcher(lower).find()) {
                return e.getValue();
            }
        }
        return Category.UNCATEGORIZED;
    }

    static TransactionKind kindOf(String segment) {
        if (REFUND_WORDS.matcher(segment).find()) {
            return TransactionKind.REFUND;
        }
        if (TOP_UP_WORDS.matcher(segment).find()) {
            return TransactionKind.TOP_UP;
        }
        if (INCOME_WORDS.matcher(segment).find()) {
            return TransactionKind.INCOME;
        }
        return TransactionKind.EXPENSE;
    }

    private static String capitalise(String s) {
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static String shorten(String s) {
        return s.length() <= 40 ? s : s.substring(0, 40) + "…";
    }
}
