package my.unibudget.plans;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Financial plans (schema v0.1 §06). Every statement is scoped by {@code user_id}. */
@Repository
public class PlanRepository {

    static final String COLUMNS = "id, name, term, target_sen, prior_sen, reserved_sen, date, pinned, rank, paused";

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
                        + " returning " + COLUMNS)
                .param("u", userId).param("name", name).param("term", term).param("target", targetSen)
                .param("prior", priorSen).param("reserved", reservedSen).param("date", date)
                .param("pinned", pinned).param("rank", rank)
                .query(PlanRepository::map).single();
    }

    public List<FinancialPlan> list(UUID userId) {
        return jdbc.sql("select " + COLUMNS + " from financial_plans where user_id = :u order by created_at, id")
                .param("u", userId).query(PlanRepository::map).list();
    }

    public Optional<FinancialPlan> find(UUID userId, UUID id) {
        return jdbc.sql("select " + COLUMNS + " from financial_plans where user_id = :u and id = :id")
                .param("u", userId).param("id", id).query(PlanRepository::map).optional();
    }

    public void updateDetails(UUID userId, UUID id, String name, String term, long targetSen, long priorSen,
                              LocalDate date) {
        jdbc.sql("update financial_plans set name = :name, term = :term, target_sen = :target, prior_sen = :prior,"
                        + " date = :date, updated_at = now() where user_id = :u and id = :id")
                .param("u", userId).param("id", id).param("name", name).param("term", term)
                .param("target", targetSen).param("prior", priorSen).param("date", date)
                .update();
    }

    public void setPin(UUID userId, UUID id, boolean pinned, int rank) {
        jdbc.sql("update financial_plans set pinned = :pinned, rank = :rank, updated_at = now()"
                        + " where user_id = :u and id = :id")
                .param("u", userId).param("id", id).param("pinned", pinned).param("rank", rank).update();
    }

    public void setPaused(UUID userId, UUID id, boolean paused) {
        jdbc.sql("update financial_plans set paused = :paused, updated_at = now() where user_id = :u and id = :id")
                .param("u", userId).param("id", id).param("paused", paused).update();
    }

    public void setReserved(UUID userId, UUID id, long reservedSen) {
        jdbc.sql("update financial_plans set reserved_sen = :r, updated_at = now() where user_id = :u and id = :id")
                .param("u", userId).param("id", id).param("r", reservedSen).update();
    }

    public boolean delete(UUID userId, UUID id) {
        return jdbc.sql("delete from financial_plans where user_id = :u and id = :id")
                .param("u", userId).param("id", id).update() == 1;
    }

    static FinancialPlan map(ResultSet rs, int n) throws SQLException {
        return new FinancialPlan(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("term"),
                rs.getLong("target_sen"), rs.getLong("prior_sen"), rs.getLong("reserved_sen"),
                rs.getObject("date", LocalDate.class), rs.getBoolean("pinned"), rs.getInt("rank"),
                rs.getBoolean("paused"));
    }
}
