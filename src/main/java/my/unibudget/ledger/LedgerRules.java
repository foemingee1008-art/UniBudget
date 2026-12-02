package my.unibudget.ledger;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;

/**
 * Pure RC6 ledger rules, ported 1:1 from {@code TransactionLedger.valid / same / match / status}
 * (lib/features/transactions/transaction_ledger.dart). No I/O; covered by unit tests.
 */
public final class LedgerRules {

    private LedgerRules() {
    }

    public static final String READY = "READY";
    public static final String NEEDS_REVIEW = "NEEDS_REVIEW";
    public static final String POSSIBLE_DUPLICATE = "POSSIBLE_DUPLICATE";

    /** RC6 {@code valid}: what a record must satisfy to be confirmed. */
    public static boolean valid(LedgerRecord r, LocalDate today) {
        return r.name() != null && !r.name().strip().isEmpty()
                && r.amountSen() != null && r.amountSen() > 0 && r.amountSen() <= Vocabulary.MAX_LEDGER_SEN
                && r.category() != null && !r.category().isEmpty() && !Vocabulary.UNCATEGORISED.equals(r.category())
                && r.type() != null && Vocabulary.TYPES.contains(r.type())
                && !r.typeReview()
                && (r.history() || (r.date() != null && !r.date().isAfter(today)));
    }

    /** RC6 {@code same}: different id, same trimmed lower-case name, amount, type and calendar day (both dated). */
    public static boolean same(LedgerRecord a, LedgerRecord b) {
        return !a.id().equals(b.id())
                && nameKey(a.name()).equals(nameKey(b.name()))
                && a.amountSen() != null && a.amountSen().equals(b.amountSen())
                && a.type() != null && a.type().equals(b.type())
                && a.date() != null && b.date() != null && a.date().equals(b.date());
    }

    /**
     * RC6 {@code match}: a possible duplicate among confirmed records, or among drafts that arrived BEFORE this
     * one ({@code draftsInOrder} is in arrival order).
     */
    public static boolean hasMatch(LedgerRecord r, List<LedgerRecord> confirmed, List<LedgerRecord> draftsInOrder) {
        for (LedgerRecord x : confirmed) {
            if (same(x, r)) {
                return true;
            }
        }
        for (LedgerRecord x : draftsInOrder) {
            if (x.id().equals(r.id())) {
                break;
            }
            if (same(x, r)) {
                return true;
            }
        }
        return false;
    }

    /** RC6 {@code status}: Needs review → Duplicates (unless Keep both) → Ready. */
    public static String reviewStatus(LedgerRecord r, LocalDate today, List<LedgerRecord> confirmed,
                                      List<LedgerRecord> draftsInOrder) {
        if (!valid(r, today)) {
            return NEEDS_REVIEW;
        }
        if (!r.duplicateResolved() && hasMatch(r, confirmed, draftsInOrder)) {
            return POSSIBLE_DUPLICATE;
        }
        return READY;
    }

    static String nameKey(String name) {
        return name == null ? "" : name.strip().toLowerCase(Locale.ROOT);
    }
}
