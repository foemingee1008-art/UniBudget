package my.unibudget.transaction;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import my.unibudget.common.Money;

/** Shared column mapping for {@code transactions} and {@code transaction_drafts}, which have the same entry columns. */
public final class EntryRows {

    private EntryRows() {
    }

    public static EntryDetails details(ResultSet rs) throws SQLException {
        return new EntryDetails(
                rs.getString("name"),
                Money.ofSen(rs.getLong("amount_sen")),
                Category.fromDb(rs.getString("category")),
                TransactionKind.fromDb(rs.getString("kind")),
                rs.getObject("occurred_on", java.time.LocalDate.class),
                rs.getBoolean("is_essential"));
    }

    public static Map<String, Object> params(EntryDetails d) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("name", d.name());
        p.put("amountSen", d.amount().sen());
        p.put("category", d.category().dbValue());
        p.put("kind", d.kind().dbValue());
        p.put("occurredOn", d.occurredOn());
        p.put("essential", d.essential());
        return p;
    }
}
