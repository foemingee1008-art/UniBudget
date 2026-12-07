package my.unibudget.account;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import my.unibudget.api.V2Field;
import my.unibudget.config.AppProperties;
import my.unibudget.ledger.LedgerService.AdjustmentView;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** financial_profiles, onboarding_drafts, balance_adjustments and the user's name. Scoped by user id. */
@Repository
public class ProfileRepository {

    private final JdbcClient jdbc;
    private final ZoneId zone;

    public ProfileRepository(JdbcClient jdbc, AppProperties properties) {
        this.jdbc = jdbc;
        this.zone = properties.zone();
    }

    /** Contract §06 financial profile. {@code monthlyIncomeSen} applies RC6's weekly formula. */
    public record FinancialProfile(String name, boolean onboardingComplete, Long openingSen, long openingDeltaSen,
                                   long incomeSen, String incomeFrequency, long monthlyIncomeSen,
                                   long essentialSen, long reserveSen,
                                   @V2Field Long essentialMonthlySen) {
    }

    public record OnboardingDraft(int resumeStep, String payload, OffsetDateTime updatedAt) {
    }

    public boolean isOnboarded(UUID userId) {
        return jdbc.sql("select onboarding_complete from financial_profiles where user_id = :u")
                .param("u", userId).query(Boolean.class).optional().orElse(false);
    }

    public FinancialProfile profile(UUID userId) {
        return jdbc.sql("""
                select u.name, p.onboarding_complete, p.opening_sen, p.opening_delta_sen, p.income_sen,
                       p.income_frequency, p.essential_sen, p.reserve_sen, p.essential_monthly_sen
                from financial_profiles p join users u on u.id = p.user_id where p.user_id = :u""")
                .param("u", userId)
                .query((rs, n) -> {
                    long income = rs.getLong("income_sen");
                    String freq = rs.getString("income_frequency");
                    long opening = rs.getLong("opening_sen");
                    Long openingSen = rs.wasNull() ? null : opening;   // read wasNull right after getLong
                    long monthly = rs.getLong("essential_monthly_sen");
                    Long monthlySen = rs.wasNull() ? null : monthly;
                    return new FinancialProfile(rs.getString("name"), rs.getBoolean("onboarding_complete"),
                            openingSen, rs.getLong("opening_delta_sen"), income, freq,
                            monthlyIncome(income, freq), rs.getLong("essential_sen"), rs.getLong("reserve_sen"),
                            monthlySen);
                })
                .single();
    }

    /** RC6 MoreState.monthlyIncomeSen: Weekly → (income × 52 + 6) ÷ 12 (integer); otherwise unchanged. */
    public static long monthlyIncome(long incomeSen, String frequency) {
        return "Weekly".equals(frequency) ? Math.floorDiv(Math.addExact(Math.multiplyExact(incomeSen, 52), 6), 12) : incomeSen;
    }

    /**
     * The onboarding essential amount is "still due this month" from this moment (financial model v2 boundary,
     * docs/FINANCIAL_MODEL_V2.md §11.1). {@code periodStart} is the 1st of the current Malaysian month.
     */
    public void completeOnboarding(UUID userId, long openingSen, long incomeSen, String frequency,
                                   long essentialSen, long reserveSen, LocalDate periodStart) {
        jdbc.sql("""
                update financial_profiles set onboarding_complete = true, opening_sen = :opening, opening_delta_sen = 0,
                    income_sen = :income, income_frequency = :freq, essential_sen = :essential, reserve_sen = :reserve,
                    essential_basis_at = clock_timestamp(), essential_basis_kind = 'REMAINING',
                    essential_period_start = :ps, updated_at = now()
                where user_id = :u""")
                .param("u", userId).param("opening", openingSen).param("income", incomeSen).param("freq", frequency)
                .param("essential", essentialSen).param("reserve", reserveSen).param("ps", periodStart)
                .update();
    }

    /**
     * Settings edit. A <b>changed</b> essential amount means "still due from now" and moves the boundary; sending
     * the same amount again (an app that sends every field) keeps the boundary, so remaining is not reset.
     */
    public void updateSettings(UUID userId, long incomeSen, String frequency, long essentialSen, long reserveSen,
                               LocalDate periodStart) {
        jdbc.sql("""
                update financial_profiles set income_sen = :income, income_frequency = :freq,
                    essential_basis_at = case when essential_sen <> :essential or essential_basis_at is null
                                              then clock_timestamp() else essential_basis_at end,
                    essential_basis_kind = case when essential_sen <> :essential or essential_basis_at is null
                                                then 'REMAINING' else essential_basis_kind end,
                    essential_period_start = case when essential_sen <> :essential or essential_basis_at is null
                                                  then :ps else essential_period_start end,
                    essential_sen = :essential, reserve_sen = :reserve, updated_at = now()
                where user_id = :u""")
                .param("u", userId).param("income", incomeSen).param("freq", frequency)
                .param("essential", essentialSen).param("reserve", reserveSen).param("ps", periodStart)
                .update();
    }

    /** The usual monthly essential budget, used as the provisional amount for a new month. Never cash. */
    public void updateEssentialMonthly(UUID userId, long monthlySen) {
        jdbc.sql("update financial_profiles set essential_monthly_sen = :m, updated_at = now() where user_id = :u")
                .param("u", userId).param("m", monthlySen).update();
    }

    /**
     * Confirms this month's essential budget (financial model v2, docs/FINANCIAL_MODEL_V2.md §2.3, §11.1).
     * FULL_PERIOD counts from the 1st, 00:00 Malaysia time; REMAINING counts from now.
     */
    public void confirmEssentialBudget(UUID userId, long periodBudgetSen, String kind, LocalDate periodStart,
                                       Long monthlySen) {
        jdbc.sql("""
                update financial_profiles set essential_sen = :budget, essential_basis_kind = :kind,
                    essential_basis_at = case when :kind = 'FULL_PERIOD' then :startAt else clock_timestamp() end,
                    essential_period_start = :ps,
                    essential_monthly_sen = coalesce(:monthly, essential_monthly_sen), updated_at = now()
                where user_id = :u""")
                .param("u", userId).param("budget", periodBudgetSen).param("kind", kind).param("ps", periodStart)
                .param("startAt", periodStart.atStartOfDay(zone).toOffsetDateTime())
                .param("monthly", monthlySen, java.sql.Types.BIGINT)
                .update();
    }

    public void updateName(UUID userId, String name) {
        jdbc.sql("update users set name = :name, updated_at = now() where id = :u")
                .param("u", userId).param("name", name).update();
    }

    public Optional<OnboardingDraft> onboardingDraft(UUID userId) {
        return jdbc.sql("select resume_step, payload::text as payload, updated_at from onboarding_drafts where user_id = :u")
                .param("u", userId)
                .query((rs, n) -> new OnboardingDraft(rs.getInt("resume_step"), rs.getString("payload"),
                        rs.getObject("updated_at", OffsetDateTime.class)))
                .optional();
    }

    public OnboardingDraft saveOnboardingDraft(UUID userId, int resumeStep, String payloadJson) {
        return jdbc.sql("""
                insert into onboarding_drafts (user_id, resume_step, payload) values (:u, :step, cast(:payload as jsonb))
                on conflict (user_id) do update set resume_step = excluded.resume_step, payload = excluded.payload,
                    updated_at = now()
                returning resume_step, payload::text as payload, updated_at""")
                .param("u", userId).param("step", resumeStep).param("payload", payloadJson)
                .query((rs, n) -> new OnboardingDraft(rs.getInt("resume_step"), rs.getString("payload"),
                        rs.getObject("updated_at", OffsetDateTime.class)))
                .single();
    }

    public void deleteOnboardingDraft(UUID userId) {
        jdbc.sql("delete from onboarding_drafts where user_id = :u").param("u", userId).update();
    }

    public AdjustmentView insertAdjustment(UUID userId, long deltaSen, String reason, long revision) {
        return jdbc.sql("insert into balance_adjustments (user_id, delta_sen, reason, revision)"
                        + " values (:u, :d, :r, :rev) returning id, delta_sen, reason, created_at, revision")
                .param("u", userId).param("d", deltaSen).param("r", reason).param("rev", revision)
                .query(this::mapAdjustment).single();
    }

    public List<AdjustmentView> adjustments(UUID userId, int offset, int limit) {
        return jdbc.sql("select id, delta_sen, reason, created_at, revision from balance_adjustments"
                        + " where user_id = :u order by created_at desc, id desc limit :limit offset :offset")
                .param("u", userId).param("limit", limit).param("offset", offset)
                .query(this::mapAdjustment).list();
    }

    private AdjustmentView mapAdjustment(ResultSet rs, int n) throws SQLException {
        LocalDate day = rs.getObject("created_at", OffsetDateTime.class).atZoneSameInstant(zone).toLocalDate();
        return new AdjustmentView(rs.getObject("id", UUID.class), rs.getLong("delta_sen"), rs.getString("reason"),
                day, rs.getLong("revision"));
    }
}
