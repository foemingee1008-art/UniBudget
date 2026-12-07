package my.unibudget.ledger;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import my.unibudget.api.V2Field;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * One row of the single ledger (drafts and confirmed records), mirroring RC6 {@code LedgerRecord}.
 * {@code importFingerprint} is protected server metadata: never returned and never client-editable after
 * creation (only {@code hasImportFingerprint} is exposed).
 */
public record LedgerRecord(
        UUID id,
        String status,
        String name,
        Long amountSen,
        String currency,
        String type,
        String category,
        String source,
        LocalDate date,
        String note,
        boolean history,
        boolean duplicateResolved,
        @JsonIgnore String importFingerprint,
        String categoryStatus,
        boolean typeReview,
        @JsonIgnore Long draftOrder,
        Instant createdAt,
        Instant updatedAt,
        @V2Field String fundingSource,
        @JsonIgnore String effect) {

    /** A record with a funding source whose allocation has not been computed. */
    public LedgerRecord(UUID id, String status, String name, Long amountSen, String currency, String type,
                        String category, String source, LocalDate date, String note, boolean history,
                        boolean duplicateResolved, String importFingerprint, String categoryStatus,
                        boolean typeReview, Long draftOrder, Instant createdAt, Instant updatedAt,
                        String fundingSource) {
        this(id, status, name, amountSen, currency, type, category, source, date, note, history, duplicateResolved,
                importFingerprint, categoryStatus, typeReview, draftOrder, createdAt, updatedAt, fundingSource, null);
    }

    /** A record without a funding source (the fields before financial model v2). */
    public LedgerRecord(UUID id, String status, String name, Long amountSen, String currency, String type,
                        String category, String source, LocalDate date, String note, boolean history,
                        boolean duplicateResolved, String importFingerprint, String categoryStatus,
                        boolean typeReview, Long draftOrder, Instant createdAt, Instant updatedAt) {
        this(id, status, name, amountSen, currency, type, category, source, date, note, history, duplicateResolved,
                importFingerprint, categoryStatus, typeReview, draftOrder, createdAt, updatedAt, null, null);
    }

    public static final String DRAFT = "draft";
    public static final String CONFIRMED = "confirmed";

    @JsonProperty("hasImportFingerprint")
    public boolean hasImportFingerprint() {
        return importFingerprint != null;
    }

    /**
     * Which allocation this record uses (docs/FINANCIAL_MODEL_V2.md §3): PENDING, HISTORY, INCOME, TRANSFER,
     * SUBSCRIPTION, ESSENTIAL, OUTSIDE_PERIOD or FLEXIBLE. A financial model v2 field.
     */
    @V2Field
    @JsonProperty("fundingEffect")
    public String fundingEffect() {
        return effect != null ? effect : Allocations.contextFree(this);
    }

    public LedgerRecord withEffect(String effect) {
        return new LedgerRecord(id, status, name, amountSen, currency, type, category, source, date, note, history,
                duplicateResolved, importFingerprint, categoryStatus, typeReview, draftOrder, createdAt, updatedAt,
                fundingSource, effect);
    }

    @JsonIgnore
    public boolean isDraft() {
        return DRAFT.equals(status);
    }

    /** RC6 cashDelta: 0 for history and Transfer; -amount for Expense; +amount for Income or Refund. */
    @JsonIgnore
    public long cashDelta() {
        if (history || amountSen == null || type == null) {
            return 0;
        }
        return switch (type) {
            case "Expense" -> -amountSen;
            case "Income", "Refund" -> amountSen;
            default -> 0;
        };
    }

    /** RC6 netExpense: Expense counts, Refund offsets, others zero. */
    @JsonIgnore
    public long netExpense() {
        if (amountSen == null || type == null) {
            return 0;
        }
        return switch (type) {
            case "Expense" -> amountSen;
            case "Refund" -> -amountSen;
            default -> 0;
        };
    }
}
