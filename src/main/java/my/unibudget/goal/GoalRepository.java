package my.unibudget.goal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import my.unibudget.common.Money;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Goals, always scoped by {@code user_id}. */
@Repository
public class GoalRepository {

    private final JdbcClient jdbc;

    public GoalRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<Goal> findAll(UUID userId) {
        return jdbc.sql("select * from goals where user_id = :userId order by created_at")
                .param("userId", userId)
                .query(GoalRepository::map)
                .list();
    }

    public Optional<Goal> find(UUID userId, UUID id) {
        return jdbc.sql("select * from goals where user_id = :userId and id = :id")
                .param("userId", userId)
                .param("id", id)
                .query(GoalRepository::map)
                .optional();
    }

    public void insert(UUID userId, String name, Money target, Money reserved, LocalDate targetDate) {
        jdbc.sql("insert into goals (user_id, name, target_amount_sen, reserved_amount_sen, target_date)"
                        + " values (:userId, :name, :target, :reserved, :targetDate)")
                .param("userId", userId)
                .param("name", name)
                .param("target", target.sen())
                .param("reserved", reserved.sen())
                .param("targetDate", targetDate)
                .update();
    }

    public boolean update(UUID userId, UUID id, String name, Money target, Money reserved, LocalDate targetDate) {
        return jdbc.sql("update goals set name = :name, target_amount_sen = :target, reserved_amount_sen = :reserved,"
                        + " target_date = :targetDate, updated_at = now() where user_id = :userId and id = :id")
                .param("userId", userId)
                .param("id", id)
                .param("name", name)
                .param("target", target.sen())
                .param("reserved", reserved.sen())
                .param("targetDate", targetDate)
                .update() == 1;
    }

    public boolean updateStatus(UUID userId, UUID id, GoalStatus status) {
        return jdbc.sql("update goals set status = :status, updated_at = now() where user_id = :userId and id = :id")
                .param("userId", userId)
                .param("id", id)
                .param("status", status.dbValue())
                .update() == 1;
    }

    public boolean delete(UUID userId, UUID id) {
        return jdbc.sql("delete from goals where user_id = :userId and id = :id")
                .param("userId", userId)
                .param("id", id)
                .update() == 1;
    }

    private static Goal map(ResultSet rs, int row) throws SQLException {
        return new Goal(
                rs.getObject("id", UUID.class),
                rs.getObject("user_id", UUID.class),
                rs.getString("name"),
                Money.ofSen(rs.getLong("target_amount_sen")),
                Money.ofSen(rs.getLong("reserved_amount_sen")),
                rs.getObject("target_date", LocalDate.class),
                GoalStatus.fromDb(rs.getString("status")));
    }
}
