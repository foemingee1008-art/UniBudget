package my.unibudget.profile;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import my.unibudget.common.Money;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class ProfileRepository {

    private final JdbcClient jdbc;

    public ProfileRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<FinancialProfile> find(UUID userId) {
        return jdbc.sql("select * from profiles where user_id = :userId")
                .param("userId", userId)
                .query(ProfileRepository::map)
                .optional();
    }

    public void upsert(FinancialProfile p) {
        jdbc.sql("""
                insert into profiles (user_id, display_name, onboarding_complete, opening_balance_sen, balance_as_of,
                                      expected_monthly_income_sen, essential_budget_sen, emergency_reserve_sen, updated_at)
                values (:userId, :displayName, :complete, :opening, :asOf, :income, :essential, :reserve, now())
                on conflict (user_id) do update set
                    display_name = excluded.display_name,
                    onboarding_complete = excluded.onboarding_complete,
                    opening_balance_sen = excluded.opening_balance_sen,
                    balance_as_of = excluded.balance_as_of,
                    expected_monthly_income_sen = excluded.expected_monthly_income_sen,
                    essential_budget_sen = excluded.essential_budget_sen,
                    emergency_reserve_sen = excluded.emergency_reserve_sen,
                    updated_at = now()
                """)
                .param("userId", p.userId())
                .param("displayName", p.displayName())
                .param("complete", p.onboardingComplete())
                .param("opening", p.openingBalance().sen())
                .param("asOf", p.balanceAsOf())
                .param("income", p.expectedMonthlyIncome().sen())
                .param("essential", p.essentialBudget().sen())
                .param("reserve", p.emergencyReserve().sen())
                .update();
    }

    private static FinancialProfile map(ResultSet rs, int row) throws SQLException {
        return new FinancialProfile(
                rs.getObject("user_id", UUID.class),
                rs.getString("display_name"),
                rs.getBoolean("onboarding_complete"),
                Money.ofSen(rs.getLong("opening_balance_sen")),
                rs.getObject("balance_as_of", LocalDate.class),
                Money.ofSen(rs.getLong("expected_monthly_income_sen")),
                Money.ofSen(rs.getLong("essential_budget_sen")),
                Money.ofSen(rs.getLong("emergency_reserve_sen")));
    }
}
