package my.unibudget.draft;

import java.util.List;
import my.unibudget.transaction.EntryDetails;
import my.unibudget.transaction.EntrySource;

/**
 * Result of turning free text into entries.
 *
 * @param notes user-facing remarks, e.g. "Couldn't find an amount in: 'coffee'" or that the AI was unavailable
 */
public record ParseOutcome(List<EntryDetails> entries, EntrySource source, List<String> notes) {
}
