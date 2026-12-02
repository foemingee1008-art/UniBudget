package my.unibudget.plans;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Financial plans (schema v0.1 §06). R2 uses it for the onboarding goal and bootstrap; R4 adds the full API. */
@Repository
public class PlanRepository {

    private final JdbcClient jdbc;

    public PlanRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** RC6 FinancialPlan fields. Saved = prior + reserved; reservations are allocations, not payments. */
    public record FinancialPlan(UUID id, String name, String term, long targetSen, long priorSen, long reservedSen,
                                LocalDate date, boolean pinned, int rank, boolean paused) {
    }

    public FinancialPlan insert(UUID userId, String name, String term, long targetSen, long priorSen,
                                long reservedSen, LocalDate date, boolean pinned, int rank) {
        return jdbc.sql("insert into financial_plans (user_id, name, term, target_sen, prior_sen, reserved_sen, date,"
                        + " pinned, rank) values (:u, :name, :term, :target, :prior, :reserved, :date, :pinned, :rank)"
                        + " returning id, name, term, target_sen, prior_sen, reserved_sen, date, pinned, rank, paused")
                .param("u", userId).param("name", name).param("term", term).param("target", targetSen)
                .param("prior", priorSen).param("reserved", reservedSen).param("date", date)
                .param("pinned", pinned).param("rank", rank)
                .query(PlanRepository::map).single();
    }

    public List<FinancialPlan> list(UUID userId) {
        return jdbc.sql("select id, name, term, target_sen, prior_sen, reserved_sen, date, pinned, rank, paused"
                        + " from financial_plans where user_id = :u order by created_at, id")
                .param("u", userId).query(PlanRepository::map).list();
    }

    static FinancialPlan map(ResultSet rs, int n) throws SQLException {
        return new FinancialPlan(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("term"),
                rs.getLong("target_sen"), rs.getLong("prior_sen"), rs.getLong("reserved_sen"),
                rs.getObject("date", LocalDate.class), rs.getBoolean("pinned"), rs.getInt("rank"),
                rs.getBoolean("paused"));
    }
}
