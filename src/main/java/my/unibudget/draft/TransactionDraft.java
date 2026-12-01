package my.unibudget.draft;

import java.util.UUID;
import my.unibudget.transaction.EntryDetails;
import my.unibudget.transaction.EntrySource;

/**
 * An unconfirmed entry awaiting review. Saved so a page refresh does not lose it, but never included
 * in any balance, summary or report.
 */
public record TransactionDraft(UUID id, UUID userId, UUID batchId, EntryDetails details, EntrySource source) {
}
