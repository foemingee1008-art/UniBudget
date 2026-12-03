package my.unibudget.subscriptions;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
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

    /** True when this subscription's reserve counts toward planned funds today. */
    public static boolean reserveCounts(Tracked s, List<Payment> payments, LocalDate today) {
        if (!s.active() || !s.reserve() || s.date() == null) {
            return false;
        }
        long d = daysUntil(s.date(), today);
        return d >= 0 && d <= RESERVE_WINDOW_DAYS && !renewalAlreadyRecorded(s, payments);
    }

    /** An exact confirmed payment for this renewal (same name key, date and amount) is already in cash. */
    static boolean renewalAlreadyRecorded(Tracked s, List<Payment> payments) {
        String key = nameKey(s.name());
        return payments.stream().anyMatch(p -> p.date() != null && p.date().equals(s.date())
                && p.amountSen() == s.amountSen() && nameKey(p.name()).equals(key));
    }

    /** RC6 subscriptionSen: eligible renewal reserves (each counted once). */
    public static long reserveSen(List<? extends Tracked> subs, List<Payment> payments, LocalDate today) {
        long total = 0;
        for (Tracked s : subs) {
            if (reserveCounts(s, payments, today)) {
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

    /** RC6 potential: a confirmed non-history Expense whose name looks like a subscription. */
    public static boolean potential(String name) {
        return name != null && POTENTIAL.matcher(name).find();
    }
}
