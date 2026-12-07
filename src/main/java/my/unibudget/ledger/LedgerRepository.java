package my.unibudget.ledger;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Ledger rows (drafts + confirmed). Every statement is scoped by {@code user_id}. */
@Repository
public class LedgerRepository {

    static final String COLUMNS = "id, status, name, amount_sen, currency, type, category, source, date, note, history,"
            + " duplicate_resolved, import_fingerprint, category_status, type_review, draft_order, created_at, updated_at,"
            + " funding_source";

    private final JdbcClient jdbc;

    public LedgerRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Editable fields of a record. */
    public record Fields(String name, Long amountSen, String type, String category, LocalDate date, String note,
                         String categoryStatus, boolean typeReview, String fundingSource) {

        /** Fields without a funding source. */
        public Fields(String name, Long amountSen, String type, String category, LocalDate date, String note,
                      String categoryStatus, boolean typeReview) {
            this(name, amountSen, type, category, date, note, categoryStatus, typeReview, null);
        }
    }

    public record Filter(String status, LocalDate from, LocalDate to, String type, String category,
                         boolean includeHistory) {
    }

    public LedgerRecord insert(UUID userId, String status, Fields f, String source, boolean history,
                               String importFingerprint) {
        return jdbc.sql("insert into ledger_records (user_id, status, name, amount_sen, type, category, source, date,"
                        + " note, history, import_fingerprint, category_status, type_review, funding_source)"
                        + " values (:u, :status, :name, :amount, :type, :category, :source, :date, :note, :history,"
                        + " :fp, :cs, :tr, :fs) returning " + COLUMNS)
                .param("u", userId).param("status", status)
                .param("name", f.name()).param("amount", f.amountSen()).param("type", f.type())
                .param("category", f.category()).param("source", source).param("date", f.date())
                .param("note", f.note()).param("history", history).param("fp", importFingerprint)
                .param("cs", f.categoryStatus()).param("tr", f.typeReview()).param("fs", f.fundingSource())
                .query(LedgerRepository::map)
                .single();
    }

    public Optional<LedgerRecord> find(UUID userId, UUID id) {
        return jdbc.sql("select " + COLUMNS + " from ledger_records where user_id = :u and id = :id")
                .param("u", userId).param("id", id)
                .query(LedgerRepository::map).optional();
    }

    public LedgerRecord update(UUID userId, UUID id, Fields f) {
        return jdbc.sql("update ledger_records set name = :name, amount_sen = :amount, type = :type,"
                        + " category = :category, date = :date, note = :note, category_status = :cs, type_review = :tr,"
                        + " funding_source = :fs, updated_at = clock_timestamp()"
                        + " where user_id = :u and id = :id returning " + COLUMNS)
                .param("u", userId).param("id", id)
                .param("name", f.name()).param("amount", f.amountSen()).param("type", f.type())
                .param("category", f.category()).param("date", f.date()).param("note", f.note())
                .param("cs", f.categoryStatus()).param("tr", f.typeReview()).param("fs", f.fundingSource())
                .query(LedgerRepository::map).single();
    }

    public void setDuplicateResolved(UUID userId, UUID id) {
        jdbc.sql("update ledger_records set duplicate_resolved = true, updated_at = clock_timestamp()"
                        + " where user_id = :u and id = :id")
                .param("u", userId).param("id", id).update();
    }

    public LedgerRecord confirm(UUID userId, UUID id) {
        return jdbc.sql("update ledger_records set status = 'confirmed', updated_at = clock_timestamp()"
                        + " where user_id = :u and id = :id and status = 'draft' returning " + COLUMNS)
                .param("u", userId).param("id", id)
                .query(LedgerRepository::map).single();
    }

    public boolean delete(UUID userId, UUID id) {
        return jdbc.sql("delete from ledger_records where user_id = :u and id = :id")
                .param("u", userId).param("id", id).update() == 1;
    }

    /** Drafts in arrival order (RC6 review order). */
    public List<LedgerRecord> drafts(UUID userId) {
        return jdbc.sql("select " + COLUMNS + " from ledger_records where user_id = :u and status = 'draft'"
                        + " order by draft_order, id")
                .param("u", userId).query(LedgerRepository::map).list();
    }

    /** Confirmed records that would fuzzy-match {@code r} (same trimmed lower-case name, amount, type and day). */
    public List<LedgerRecord> confirmedMatches(UUID userId, LedgerRecord r) {
        if (r.date() == null || r.type() == null || r.amountSen() == null) {
            return List.of();
        }
        return jdbc.sql("select " + COLUMNS + " from ledger_records where user_id = :u and status = 'confirmed'"
                        + " and lower(btrim(name)) = :name and amount_sen = :amount and type = :type and date = :date"
                        + " and id <> :id")
                .param("u", userId).param("name", LedgerRules.nameKey(r.name())).param("amount", r.amountSen())
                .param("type", r.type()).param("date", r.date()).param("id", r.id())
                .query(LedgerRepository::map).list();
    }

    /** Separate statement analytics; never part of balance/ledger queries. */
    public List<my.unibudget.reports.TngTrend.Row> tngAnalysis(UUID userId, LocalDate from, LocalDate end) {
        return jdbc.sql("select date, signed_sen, kind from public.tng_analysis_rows where user_id=:u and date>=:from and date<:end order by date")
                .param("u", userId).param("from", from).param("end", end)
                .query((rs, n) -> new my.unibudget.reports.TngTrend.Row(rs.getObject("date", LocalDate.class), rs.getLong("signed_sen"), rs.getString("kind"))).list();
    }

    /** Confirmed, dated, non-history records with {@code from <= date < to} (report and forecast input). */
    public List<LedgerRecord> confirmedDated(UUID userId, LocalDate from, LocalDate to) {
        return jdbc.sql("select " + COLUMNS + " from ledger_records where user_id = :u and status = 'confirmed'"
                        + " and not history and date is not null and date >= :from and date < :to order by date, id")
                .param("u", userId).param("from", from).param("to", to)
                .query(LedgerRepository::map).list();
    }

    public boolean fingerprintTaken(UUID userId, String source, String fingerprint) {
        return jdbc.sql("select exists(select 1 from ledger_records where user_id = :u and source = :s"
                        + " and import_fingerprint = :fp)")
                .param("u", userId).param("s", source).param("fp", fingerprint)
                .query(Boolean.class).single();
    }

    /** Page of records ordered by date (newest first, null dates last), then id. */
    public List<LedgerRecord> list(UUID userId, Filter filter, int offset, int limit) {
        StringBuilder sql = new StringBuilder("select " + COLUMNS + " from ledger_records where user_id = :u");
        List<Object[]> params = new ArrayList<>();
        if (filter.status() != null) {
            sql.append(" and status = :status");
            params.add(new Object[] {"status", filter.status()});
        }
        if (filter.from() != null) {
            sql.append(" and date >= :from");
            params.add(new Object[] {"from", filter.from()});
        }
        if (filter.to() != null) {
            sql.append(" and date < :to");
            params.add(new Object[] {"to", filter.to()});
        }
        if (filter.type() != null) {
            sql.append(" and type = :type");
            params.add(new Object[] {"type", filter.type()});
        }
        if (filter.category() != null) {
            sql.append(" and category = :category");
            params.add(new Object[] {"category", filter.category()});
        }
        if (!filter.includeHistory()) {
            sql.append(" and not history");
        }
        sql.append(" order by date desc nulls last, id desc limit :limit offset :offset");
        JdbcClient.StatementSpec spec = jdbc.sql(sql.toString()).param("u", userId)
                .param("limit", limit).param("offset", offset);
        for (Object[] p : params) {
            spec = spec.param((String) p[0], p[1]);
        }
        return spec.query(LedgerRepository::map).list();
    }

    static LedgerRecord map(ResultSet rs, int row) throws SQLException {
        long amount = rs.getLong("amount_sen");
        Long amountSen = rs.wasNull() ? null : amount;
        long order = rs.getLong("draft_order");
        Long draftOrder = rs.wasNull() ? null : order;
        return new LedgerRecord(
                rs.getObject("id", UUID.class),
                rs.getString("status"),
                rs.getString("name"),
                amountSen,
                rs.getString("currency"),
                rs.getString("type"),
                rs.getString("category"),
                rs.getString("source"),
                rs.getObject("date", LocalDate.class),
                rs.getString("note"),
                rs.getBoolean("history"),
                rs.getBoolean("duplicate_resolved"),
                rs.getString("import_fingerprint"),
                rs.getString("category_status"),
                rs.getBoolean("type_review"),
                draftOrder,
                rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                rs.getObject("updated_at", OffsetDateTime.class).toInstant(),
                rs.getString("funding_source"));
    }
}
