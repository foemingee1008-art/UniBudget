package my.unibudget.account;

import java.util.Locale;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Keeps the application's account rows (users + financial_profiles) in step with Supabase Auth. Called after
 * every successful register/login, so accounts created before RC6 (or whose first insert failed) are
 * completed lazily. Idempotent.
 */
@Service
public class AccountService {

    private final JdbcClient jdbc;

    public AccountService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The user part of the session response (contract v0.1 §03).
     *
     * @param resumeStep 1–4 while financial onboarding is incomplete; 0 when complete
     */
    public record UserView(UUID id, String name, String email, boolean onboardingComplete, int resumeStep) {
    }

    /** Creates the account rows if missing; never overwrites an existing name. */
    @Transactional
    public UserView ensureAccount(UUID userId, String email, String preferredName) {
        String name = preferredName != null && !preferredName.isBlank() ? preferredName.strip() : defaultName(email);
        jdbc.sql("""
                insert into users (id, email, email_key, name) values (:id, :email, :key, :name)
                on conflict (id) do update set email = excluded.email, email_key = excluded.email_key, updated_at = now()""")
                .param("id", userId)
                .param("email", email)
                .param("key", emailKey(email))
                .param("name", name.length() > 80 ? name.substring(0, 80) : name)
                .update();
        jdbc.sql("insert into financial_profiles (user_id) values (:id) on conflict (user_id) do nothing")
                .param("id", userId)
                .update();
        return view(userId);
    }

    @Transactional(readOnly = true)
    public UserView view(UUID userId) {
        return jdbc.sql("""
                select u.id, u.name, u.email, p.onboarding_complete,
                       case when p.onboarding_complete then 0 else coalesce(d.resume_step, 1) end as resume_step
                from users u
                join financial_profiles p on p.user_id = u.id
                left join onboarding_drafts d on d.user_id = u.id
                where u.id = :id""")
                .param("id", userId)
                .query((rs, n) -> new UserView(rs.getObject("id", UUID.class), rs.getString("name"),
                        rs.getString("email"), rs.getBoolean("onboarding_complete"), rs.getInt("resume_step")))
                .single();
    }

    static String emailKey(String email) {
        return email == null ? "" : email.strip().toLowerCase(Locale.ROOT);
    }

    private static String defaultName(String email) {
        String local = email == null ? "" : email.strip();
        int at = local.indexOf('@');
        local = at > 0 ? local.substring(0, at) : local;
        return local.isBlank() ? "Student" : local;
    }
}
