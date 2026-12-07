package my.unibudget.ledger;

import java.util.List;

/** Exact RC6 values (contract v0.1 §04; lib/features/transactions/transaction_ledger.dart). Case-sensitive. */
public final class Vocabulary {

    private Vocabulary() {
    }

    public static final List<String> TYPES = List.of("Expense", "Income", "Refund", "Transfer");

    public static final List<String> SOURCES = List.of(
            "Manual Entry", "Smart Voice Recorder", "Screenshot Scan", "Receipt Scan",
            "TNG History Import", "Notification Detector");

    /** "Uncategorised" is a draft-only placeholder; confirmed records need a real category. */
    public static final String UNCATEGORISED = "Uncategorised";

    public static final List<String> CATEGORIES = List.of(
            "Food & Beverage", "Transport", "Education", "Entertainment", "Laundry / Services",
            "Daily Essentials", "Allowance", "Shopping", "Subscriptions", "Other", UNCATEGORISED);

    /** Financial model v2: which allocation an Expense or Refund is paid from (null = not chosen = FLEXIBLE). */
    public static final List<String> FUNDING_SOURCES = List.of("ESSENTIAL", "FLEXIBLE");

    /** Record types that can carry a funding source. */
    public static final List<String> FUNDED_TYPES = List.of("Expense", "Refund");

    public static final List<String> PLAN_TERMS = List.of("Short-term", "Long-term");

    public static final List<String> INCOME_FREQUENCIES = List.of("Monthly", "Weekly", "Irregular");

    /** Ledger amount cap (contract §04): 1..99,999,999 sen for confirmed records. */
    public static final long MAX_LEDGER_SEN = 99_999_999L;

    /** Onboarding parser cap (contract §06): up to 99,999,999,999 sen. */
    public static final long MAX_ONBOARDING_SEN = 99_999_999_999L;

    /** "More" settings and corrected-balance cap (contract §06). */
    public static final long MAX_SETTINGS_SEN = 99_999_999L;
}
