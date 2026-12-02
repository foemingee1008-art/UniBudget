package my.unibudget.transaction;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Confirmed transactions. Every query is scoped by {@code user_id}; there is no unscoped read. */
@Repository
public class TransactionRepository {

    private static final String COLUMNS =
            "id, user_id, occurred_on, name, category, kind, amount_sen, is_essential, source, created_at";

    private final JdbcClient jdbc;

    public TransactionRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<Transaction> findAll(UUID userId, TransactionFilter filter) {
        StringBuilder sql = new StringBuilder("select " + COLUMNS + " from transactions where user_id = :userId");
        if (filter.category() != null) {
            sql.append(" and category = :category");
        }
        if (filter.month() != null) {
            sql.append(" and occurred_on >= :from and occurred_on < :to");
        }
        sql.append(" order by occurred_on desc, created_at desc");
        JdbcClient.StatementSpec spec = jdbc.sql(sql.toString()).param("userId", userId);
        if (filter.category() != null) {
            spec = spec.param("category", filter.category().dbValue());
        }
        if (filter.month() != null) {
            spec = spec.param("from", filter.month().atDay(1)).param("to", filter.month().plusMonths(1).atDay(1));
        }
        return spec.query(TransactionRepository::map).list();
    }

    public List<Transaction> findRecent(UUID userId, int limit) {
        return jdbc.sql("select " + COLUMNS + " from transactions where user_id = :userId"
                        + " order by occurred_on desc, created_at desc limit :limit")
                .param("userId", userId)
                .param("limit", limit)
                .query(TransactionRepository::map)
                .list();
    }

    /** Transactions dated on or after {@code from}: the ones that count toward the live balance. */
    public List<Transaction> findOnOrAfter(UUID userId, LocalDate from) {
        return jdbc.sql("select " + COLUMNS + " from transactions where user_id = :userId and occurred_on >= :from")
                .param("userId", userId)
                .param("from", from)
                .query(TransactionRepository::map)
                .list();
    }

    public Optional<Transaction> find(UUID userId, UUID id) {
        return jdbc.sql("select " + COLUMNS + " from transactions where user_id = :userId and id = :id")
                .param("userId", userId)
                .param("id", id)
                .query(TransactionRepository::map)
                .optional();
    }

    public void insert(UUID userId, EntryDetails details, EntrySource source) {
        jdbc.sql("insert into transactions (user_id, occurred_on, name, category, kind, amount_sen, is_essential, source,"
                        // clock_timestamp(), not now(): entries confirmed together keep a stable order.
                        + " created_at) values (:userId, :occurredOn, :name, :category, :kind, :amountSen, :essential,"
                        + " :source, clock_timestamp())")
                .params(EntryRows.params(details))
                .param("userId", userId)
                .param("source", source.dbValue())
                .update();
    }

    /** @return true if a row owned by the user was updated */
    public boolean update(UUID userId, UUID id, EntryDetails details) {
        return jdbc.sql("update transactions set occurred_on = :occurredOn, name = :name, category = :category,"
                        + " kind = :kind, amount_sen = :amountSen, is_essential = :essential, updated_at = now()"
                        + " where user_id = :userId and id = :id")
                .params(EntryRows.params(details))
                .param("userId", userId)
                .param("id", id)
                .update() == 1;
    }

    /** @return true if a row owned by the user was deleted */
    public boolean delete(UUID userId, UUID id) {
        return jdbc.sql("delete from transactions where user_id = :userId and id = :id")
                .param("userId", userId)
                .param("id", id)
                .update() == 1;
    }

    private static Transaction map(ResultSet rs, int row) throws SQLException {
        return new Transaction(
                rs.getObject("id", UUID.class),
                rs.getObject("user_id", UUID.class),
                EntryRows.details(rs),
                EntrySource.fromDb(rs.getString("source")),
                toInstant(rs));
    }

    static Instant toInstant(ResultSet rs) throws SQLException {
        return rs.getObject("created_at", OffsetDateTime.class).toInstant();
    }
}
