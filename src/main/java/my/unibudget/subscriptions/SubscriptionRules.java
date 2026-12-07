package my.unibudget.subscriptions;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Port of the RC6 subscription rules in {@code planning/planning_store.dart} (TrackedSubscription, nameKey,
 * subscriptionSen, upcoming, potential). Subscriptions never create ledger payments.
 */
public final class SubscriptionRules {

    public static final List<String> CYCLES = List.of("Weekly", "Monthly", "Quarterly", "Yearly", "Unknown");
    public static final long MAX_SEN = 99_999_999L;
    public static final int MAX_NAME = 80;
    /** Reserved renewals due today..today+30 count toward planned funds. */
    public static final int RESERVE_WINDOW_DAYS = 30;
    /** Reminders show renewals due today..today+3. */
    public static final int REMINDER_WINDOW_DAYS = 3;

    private static final Pattern WHITESPACE = Pattern.compile("\\s+", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern POTENTIAL = Pattern.compile(
            "\\b(spotify|netflix|canva\\s*pro|google\\s*one|icloud|microsoft\\s*365|subscription|membership)\\b",
            Pattern.CASE_INSENSITIVE);

    private SubscriptionRules() {
    }

    /** Subscription fields the rules need. */
    public interface Tracked {
        String name();

        long amountSen();

        String cycle();

        LocalDate date();

        boolean reminder();

        boolean reserve();

        boolean active();
    }

    /** A confirmed, non-history Expense (the only records that can match a renewal). */
    public record Payment(String name, long amountSen, LocalDate date) {
    }

    /** RC6 nameKey: trim, lowercase, collapse whitespace. */
    public static String nameKey(String name) {
        return WHITESPACE.matcher(name.strip().toLowerCase(Locale.ROOT)).replaceAll(" ");
    }

    /** Annual cost: amount x 52/12/4/1; Unknown has no known annual cost (null). */
    public static Long annualSen(String cycle, long amountSen) {
        return switch (cycle) {
            case "Weekly" -> Math.multiplyExact(amountSen, 52);
            case "Monthly" -> Math.multiplyExact(amountSen, 12);
            case "Quarterly" -> Math.multiplyExact(amountSen, 4);
            case "Yearly" -> amountSen;
            default -> null;
        };
    }

    /** Sum of known annual costs of active subscriptions. */
    public static long annualSen(List<? extends Tracked> subs) {
        long total = 0;
        for (Tracked s : subs) {
            Long a = s.active() ? annualSen(s.cycle(), s.amountSen()) : null;
            if (a != null) {
                total = Math.addExact(total, a);
            }
        }
        return total;
    }

    /** RC6 monthlySen = (annual / 12).round(); annual is never negative, so this is half-up. */
    public static long monthlySen(long annualSen) {
        return (annualSen + 6) / 12;
    }

    static long daysUntil(LocalDate date, LocalDate today) {
        return ChronoUnit.DAYS.between(today, date);
    }

    /** True when this subscription's reserve counts toward planned funds today (RC6 rule). */
    public static boolean reserveCounts(Tracked s, List<Payment> payments, LocalDate today) {
        return reserveCounts(s, payments, today, false);
    }

    /**
     * {@code v2} (financial model v2, docs/FINANCIAL_MODEL_V2.md §11.3): a renewal is settled only by
     * <b>exactly one</b> exact payment. With two or more identical payments none settles and the reserve stays
     * until the user links one, so one payment can never release a reserve that another also claims. RC6 releases
     * the reserve on any exact payment.
     */
    public static boolean reserveCounts(Tracked s, List<Payment> payments, LocalDate today, boolean v2) {
        if (!s.active() || !s.reserve() || s.date() == null) {
            return false;
        }
        long d = daysUntil(s.date(), today);
        if (d < 0 || d > RESERVE_WINDOW_DAYS) {
            return false;
        }
        long matches = exactPayments(s, payments);
        return v2 ? matches != 1 : matches == 0;
    }

    /** Exact confirmed payments for this renewal: same name key, date and amount. */
    public static long exactPayments(Tracked s, List<Payment> payments) {
        return payments.stream().filter(p -> isExactPayment(s, p.name(), p.amountSen(), p.date())).count();
    }

    /** A payment with this name, amount and date exactly matches the subscription's renewal. */
    public static boolean isExactPayment(Tracked s, String name, long amountSen, LocalDate date) {
        return s.date() != null && date != null && date.equals(s.date()) && amountSen == s.amountSen()
                && name != null && nameKey(name).equals(nameKey(s.name()));
    }

    /** RC6 subscriptionSen: eligible renewal reserves (each counted once). */
    public static long reserveSen(List<? extends Tracked> subs, List<Payment> payments, LocalDate today) {
        return reserveSen(subs, payments, today, false);
    }

    public static long reserveSen(List<? extends Tracked> subs, List<Payment> payments, LocalDate today, boolean v2) {
        long total = 0;
        for (Tracked s : subs) {
            if (reserveCounts(s, payments, today, v2)) {
                total = Math.addExact(total, s.amountSen());
            }
        }
        return total;
    }

    /** RC6 upcoming: active, reminder on, renewal due today..today+3, soonest first. */
    public static <T extends Tracked> List<T> upcoming(List<T> subs, LocalDate today, boolean remindersEnabled) {
        if (!remindersEnabled) {
            return List.of();
        }
        return subs.stream()
                .filter(s -> s.active() && s.reminder() && s.date() != null)
                .filter(s -> {
                    long d = daysUntil(s.date(), today);
                    return d >= 0 && d <= REMINDER_WINDOW_DAYS;
                })
                .sorted(Comparator.comparing(Tracked::date))
                .toList();
    }

    // ---- Subscription detection phase A (docs/FINANCIAL_MODEL_V2.md §6, §11.5) ----

    /** The new detection rules (category and aliases) look back this many days; RC6 phrases stay unbounded. */
    public static final int NEW_RULE_WINDOW_DAYS = 60;

    public static final String REASON_NAME = "NAME";
    public static final String REASON_CATEGORY = "CATEGORY";

    /** Alias → service family, longest phrases first so "google one" wins over "google". Whole words only. */
    private static final Map<Pattern, String> ALIASES = new LinkedHashMap<>();

    static {
        String[][] table = {
                {"google one", "google"}, {"google play", "google"}, {"youtube", "google"}, {"google", "google"},
                {"apple music", "apple"}, {"apple tv", "apple"}, {"icloud", "apple"}, {"apple", "apple"},
                {"microsoft 365", "microsoft"}, {"office 365", "microsoft"}, {"xbox", "microsoft"},
                {"microsoft", "microsoft"},
                {"amazon prime", "amazon"}, {"prime video", "amazon"},
                {"spotify", "spotify"}, {"netflix", "netflix"}, {"disney", "disney"}, {"viu", "viu"},
                {"iqiyi", "iqiyi"}, {"canva", "canva"}, {"adobe", "adobe"}, {"chatgpt", "openai"},
                {"openai", "openai"}, {"duolingo", "duolingo"}, {"notion", "notion"}};
        for (String[] row : table) {
            ALIASES.put(Pattern.compile("\\b" + row[0].replace(" ", "\\s+") + "\\b", Pattern.CASE_INSENSITIVE),
                    row[1]);
        }
    }

    /** The service family a name belongs to (for example "YouTube Premium" → google), or null. */
    public static String family(String name) {
        if (name == null) {
            return null;
        }
        for (Map.Entry<Pattern, String> e : ALIASES.entrySet()) {
            if (e.getKey().matcher(name).find()) {
                return e.getValue();
            }
        }
        return null;
    }

    /**
     * Why a confirmed, non-history Expense is a subscription suggestion, or null if it is not. The RC6 phrases
     * apply to any date, as today. The category and alias rules apply only within the last 60 days, so old
     * payments do not flood the list. A suggestion is advice only: nothing is tracked or linked automatically.
     */
    public static String suggestionReason(String name, String category, LocalDate date, LocalDate today) {
        return suggestionReason(name, category, date, today, true);
    }

    /** With {@code phaseA} false only the RC6 phrases apply (today's behaviour). */
    public static String suggestionReason(String name, String category, LocalDate date, LocalDate today,
                                          boolean phaseA) {
        if (!phaseA) {
            return potential(name) ? REASON_NAME : null;
        }
        boolean recent = date != null && !date.isBefore(today.minusDays(NEW_RULE_WINDOW_DAYS));
        if (recent && "Subscriptions".equals(category)) {
            return REASON_CATEGORY;
        }
        if (potential(name) || (recent && family(name) != null)) {
            return REASON_NAME;
        }
        return null;
    }

    /** RC6 potential: a confirmed non-history Expense whose name looks like a subscription. */
    public static boolean potential(String name) {
        return name != null && POTENTIAL.matcher(name).find();
    }
}
