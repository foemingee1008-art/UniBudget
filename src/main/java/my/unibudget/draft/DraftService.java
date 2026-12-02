package my.unibudget.draft;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import my.unibudget.common.DomainException;
import my.unibudget.common.NotFoundException;
import my.unibudget.transaction.EntryDetails;
import my.unibudget.transaction.EntrySource;
import my.unibudget.transaction.TransactionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Draft → review → confirm. This is the only path that creates confirmed transactions.
 *
 * <p>Confirming locks the selected drafts, copies them into {@code transactions} and deletes them in a
 * single database transaction. A draft that was already confirmed no longer exists, so repeating the
 * request (double click, refresh, back button) cannot apply an amount twice.
 */
@Service
public class DraftService {

    private final DraftRepository drafts;
    private final TransactionRepository transactions;
    private final DraftParserService parser;
    private final TransactionTemplate tx;

    public DraftService(DraftRepository drafts, TransactionRepository transactions, DraftParserService parser,
                        TransactionTemplate tx) {
        this.drafts = drafts;
        this.transactions = transactions;
        this.parser = parser;
        this.tx = tx;
    }

    @Transactional(readOnly = true)
    public List<TransactionDraft> pending(UUID userId) {
        return drafts.findPending(userId);
    }

    @Transactional(readOnly = true)
    public TransactionDraft get(UUID userId, UUID id) {
        return drafts.find(userId, id).orElseThrow(() -> new NotFoundException("Draft"));
    }

    /** A manual entry still goes through review so every entry has the same approval step. */
    @Transactional
    public UUID addManual(UUID userId, EntryDetails details) {
        UUID batchId = UUID.randomUUID();
        drafts.insert(userId, batchId, details, EntrySource.MANUAL);
        return batchId;
    }

    /** Which batch the text produced, which parser ran, and user-facing notes (fallback used, items skipped). */
    public record TextResult(UUID batchId, EntrySource source, List<String> notes) {
    }

    /** Parses text into drafts. The AI call happens before the database transaction opens. */
    public TextResult addFromText(UUID userId, String text) {
        ParseOutcome outcome = parser.parse(text);
        UUID batchId = UUID.randomUUID();
        tx.executeWithoutResult(status -> {
            for (EntryDetails entry : outcome.entries()) {
                drafts.insert(userId, batchId, entry, outcome.source());
            }
        });
        return new TextResult(batchId, outcome.source(), outcome.notes());
    }

    @Transactional
    public void update(UUID userId, UUID id, EntryDetails details) {
        if (!drafts.update(userId, id, details)) {
            throw new NotFoundException("Draft");
        }
    }

    @Transactional
    public void discard(UUID userId, List<UUID> ids) {
        if (!ids.isEmpty()) {
            drafts.delete(userId, ids);
        }
    }

    @Transactional
    public void discardAll(UUID userId) {
        drafts.deleteAll(userId);
    }

    /** @return number of transactions confirmed */
    @Transactional
    public int confirm(UUID userId, List<UUID> ids) {
        Set<UUID> wanted = new LinkedHashSet<>(ids);
        if (wanted.isEmpty()) {
            throw new DomainException("Select at least one draft to confirm.");
        }
        List<TransactionDraft> locked = drafts.lockForConfirm(userId, wanted);
        if (locked.size() != wanted.size()) {
            throw new DomainException("Some drafts were already confirmed or removed. Refresh and try again.");
        }
        for (TransactionDraft d : locked) {
            transactions.insert(userId, d.details(), d.source());
        }
        drafts.delete(userId, wanted);
        return locked.size();
    }
}
