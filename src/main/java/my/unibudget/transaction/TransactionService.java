package my.unibudget.transaction;

import java.util.List;
import java.util.UUID;
import my.unibudget.common.NotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Read, edit and delete confirmed transactions. New transactions are only created by confirming drafts
 * ({@link my.unibudget.draft.DraftService#confirm}), so every entry passes through user approval.
 *
 * <p>Because the balance is derived from the ledger, editing or deleting a transaction automatically
 * corrects the balance by exactly the difference; nothing else needs updating.
 */
@Service
public class TransactionService {

    private final TransactionRepository transactions;

    public TransactionService(TransactionRepository transactions) {
        this.transactions = transactions;
    }

    @Transactional(readOnly = true)
    public List<Transaction> list(UUID userId, TransactionFilter filter) {
        return transactions.findAll(userId, filter);
    }

    @Transactional(readOnly = true)
    public List<Transaction> recent(UUID userId, int limit) {
        return transactions.findRecent(userId, limit);
    }

    @Transactional(readOnly = true)
    public Transaction get(UUID userId, UUID id) {
        return transactions.find(userId, id).orElseThrow(() -> new NotFoundException("Transaction"));
    }

    @Transactional
    public void update(UUID userId, UUID id, EntryDetails details) {
        if (!transactions.update(userId, id, details)) {
            throw new NotFoundException("Transaction");
        }
    }

    @Transactional
    public void delete(UUID userId, UUID id) {
        if (!transactions.delete(userId, id)) {
            throw new NotFoundException("Transaction");
        }
    }
}
