package my.unibudget.ledger;

import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import my.unibudget.common.ValidationException;

/**
 * Ledger fields sent by the app (contract v0.1 §04–05). On create, omitted fields take defaults; on PATCH,
 * {@code null} means "unchanged". {@code source}, {@code history} and the import fingerprint cannot be changed
 * after creation. Values are checked against the exact RC6 lists in {@link Vocabulary}.
 */
public record RecordInput(
        @Size(max = 120) String name,
        Long amountSen,
        String type,
        String category,
        String source,
        LocalDate date,
        @Size(max = 500) String note,
        @Size(max = 200) String importFingerprint,
        @Size(max = 100) String clientMutationId,
        Long expectedRevision,
        String fundingSource) {

    /** The fields before financial model v2 (no funding source). */
    public RecordInput(String name, Long amountSen, String type, String category, String source, LocalDate date,
                       String note, String importFingerprint, String clientMutationId, Long expectedRevision) {
        this(name, amountSen, type, category, source, date, note, importFingerprint, clientMutationId,
                expectedRevision, null);
    }

    /** Field-level checks shared by drafts and confirmed records (allowed values and ranges). */
    void checkValues(ValidationException.Collector c, boolean creating) {
        c.check(amountSen == null || (amountSen >= 0 && amountSen <= Vocabulary.MAX_LEDGER_SEN),
                "amountSen", "Amount must be between 0 and 99,999,999 sen.");
        c.check(type == null || Vocabulary.TYPES.contains(type),
                "type", "Use one of " + Vocabulary.TYPES + ".");
        c.check(category == null || Vocabulary.CATEGORIES.contains(category),
                "category", "Use one of the RC6 categories.");
        c.check(fundingSource == null || Vocabulary.FUNDING_SOURCES.contains(fundingSource),
                "fundingSource", "Use ESSENTIAL or FLEXIBLE.");
        if (creating) {
            c.check(source != null && Vocabulary.SOURCES.contains(source),
                    "source", "Use one of " + Vocabulary.SOURCES + ".");
        }
    }
}
