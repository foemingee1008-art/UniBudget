package my.unibudget.draft;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import my.unibudget.transaction.EntryDetails;
import my.unibudget.transaction.EntryRows;
import my.unibudget.transaction.EntrySource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Pending drafts, always scoped by {@code user_id}. */
@Repository
public class DraftRepository {

    private static final String COLUMNS =
            "id, user_id, batch_id, occurred_on, name, category, kind, amount_sen, is_essential, source";

    private final JdbcClient jdbc;

    public DraftRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<TransactionDraft> findPending(UUID userId) {
        return jdbc.sql("select " + COLUMNS + " from transaction_drafts where user_id = :userId order by created_at, id")
                .param("userId", userId)
                .query(DraftRepository::map)
                .list();
    }

    public Optional<TransactionDraft> find(UUID userId, UUID id) {
        return jdbc.sql("select " + COLUMNS + " from transaction_drafts where user_id = :userId and id = :id")
                .param("userId", userId)
                .param("id", id)
                .query(DraftRepository::map)
                .optional();
    }

    /** Locks the given drafts until the surrounding transaction ends, so a double submit confirms once. */
    public List<TransactionDraft> lockForConfirm(UUID userId, Collection<UUID> ids) {
        return jdbc.sql("select " + COLUMNS + " from transaction_drafts where user_id = :userId and id in (:ids)"
                        + " order by created_at, id for update")
                .param("userId", userId)
                .param("ids", ids)
                .query(DraftRepository::map)
                .list();
    }

    public void insert(UUID userId, UUID batchId, EntryDetails details, EntrySource source) {
        jdbc.sql("insert into transaction_drafts (user_id, batch_id, occurred_on, name, category, kind, amount_sen,"
                        + " is_essential, source, created_at) values (:userId, :batchId, :occurredOn, :name, :category, :kind,"
                        // clock_timestamp(), not now(): keeps the order entries were typed within one batch.
                        + " :amountSen, :essential, :source, clock_timestamp())")
                .params(EntryRows.params(details))
                .param("userId", userId)
                .param("batchId", batchId)
                .param("source", source.dbValue())
                .update();
    }

    public boolean update(UUID userId, UUID id, EntryDetails details) {
        return jdbc.sql("update transaction_drafts set occurred_on = :occurredOn, name = :name, category = :category,"
                        + " kind = :kind, amount_sen = :amountSen, is_essential = :essential"
                        + " where user_id = :userId and id = :id")
                .params(EntryRows.params(details))
                .param("userId", userId)
                .param("id", id)
                .update() == 1;
    }

    public int delete(UUID userId, Collection<UUID> ids) {
        return jdbc.sql("delete from transaction_drafts where user_id = :userId and id in (:ids)")
                .param("userId", userId)
                .param("ids", ids)
                .update();
    }

    public int deleteAll(UUID userId) {
        return jdbc.sql("delete from transaction_drafts where user_id = :userId")
                .param("userId", userId)
                .update();
    }

    private static TransactionDraft map(ResultSet rs, int row) throws SQLException {
        return new TransactionDraft(
                rs.getObject("id", UUID.class),
                rs.getObject("user_id", UUID.class),
                rs.getObject("batch_id", UUID.class),
                EntryRows.details(rs),
                EntrySource.fromDb(rs.getString("source")));
    }
}
