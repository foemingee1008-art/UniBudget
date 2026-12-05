package my.unibudget.more;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;
import my.unibudget.api.ApiResponse;
import my.unibudget.common.ValidationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Preferences (contract v0.1 §09, RC6 MoreState + quick_actions.dart). Not financial: no revision. Users who
 * never saved preferences get the RC6 defaults.
 */
@Service
public class PreferenceService {

    public static final List<String> QUICK_ACTIONS = List.of("Voice", "Scan", "What-if", "Import", "Manual", "Plans",
            "Subscriptions", "Inbox", "Reports", "Copilot", "Detector");
    public static final List<String> DEFAULT_QUICK_ACTIONS = List.of("Voice", "Scan", "What-if", "Import");
    /** RC6 moreLanguages, sent exactly as the app shows them. */
    public static final List<String> LANGUAGES = List.of("English", "Bahasa Melayu", "中文");
    public static final int MAX_QUICK_ACTIONS = 5;

    private final JdbcClient jdbc;

    public PreferenceService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record Preferences(List<String> quickActions, String language, boolean renewals, boolean largerText,
                              boolean reduceMotion) {

        static final Preferences DEFAULTS = new Preferences(DEFAULT_QUICK_ACTIONS, "English", true, false, false);
    }

    /** PATCH body; {@code null} = unchanged. */
    public record PreferencesPatch(List<String> quickActions, String language, Boolean renewals, Boolean largerText,
                                   Boolean reduceMotion) {
    }

    @Transactional(readOnly = true)
    public ApiResponse<Preferences> get(UUID userId) {
        return ApiResponse.of(view(userId));
    }

    /** Current preferences (also used by /bootstrap and renewal reminders). */
    public Preferences view(UUID userId) {
        return jdbc.sql("select quick_actions, language, renewals, larger_text, reduce_motion from user_preferences"
                        + " where user_id = :u")
                .param("u", userId)
                .query((rs, n) -> new Preferences(
                        List.of((String[]) rs.getArray("quick_actions").getArray()),
                        rs.getString("language"), rs.getBoolean("renewals"), rs.getBoolean("larger_text"),
                        rs.getBoolean("reduce_motion")))
                .optional().orElse(Preferences.DEFAULTS);
    }

    @Transactional
    public ApiResponse<Preferences> update(UUID userId, PreferencesPatch in) {
        ValidationException.Collector c = new ValidationException.Collector();
        if (in.quickActions() != null) {
            List<String> qa = in.quickActions();
            c.check(qa.size() <= MAX_QUICK_ACTIONS, "quickActions", "Choose at most 5 quick actions.")
                    .check(qa.stream().allMatch(a -> a != null && QUICK_ACTIONS.contains(a)), "quickActions",
                            "Use only " + QUICK_ACTIONS + ".")
                    .check(new LinkedHashSet<>(qa).size() == qa.size(), "quickActions", "Each quick action only once.");
        }
        c.check(in.language() == null || LANGUAGES.contains(in.language()), "language", "Use one of " + LANGUAGES + ".");
        c.throwIfAny();
        Preferences old = view(userId);
        Preferences p = new Preferences(
                in.quickActions() != null ? List.copyOf(in.quickActions()) : old.quickActions(),
                in.language() != null ? in.language() : old.language(),
                in.renewals() != null ? in.renewals() : old.renewals(),
                in.largerText() != null ? in.largerText() : old.largerText(),
                in.reduceMotion() != null ? in.reduceMotion() : old.reduceMotion());
        jdbc.sql("""
                        insert into user_preferences (user_id, quick_actions, language, renewals, larger_text, reduce_motion)
                        values (:u, cast(:qa as text[]), :lang, :ren, :lt, :rm)
                        on conflict (user_id) do update set quick_actions = excluded.quick_actions,
                            language = excluded.language, renewals = excluded.renewals,
                            larger_text = excluded.larger_text, reduce_motion = excluded.reduce_motion,
                            updated_at = now()""")
                .param("u", userId).param("qa", arrayLiteral(p.quickActions())).param("lang", p.language())
                .param("ren", p.renewals()).param("lt", p.largerText()).param("rm", p.reduceMotion())
                .update();
        return ApiResponse.of(p);
    }

    /** PostgreSQL array literal; values come only from {@link #QUICK_ACTIONS} (no quotes or commas). */
    static String arrayLiteral(List<String> values) {
        List<String> quoted = new ArrayList<>();
        for (String v : values) {
            quoted.add('"' + v + '"');
        }
        return "{" + String.join(",", quoted) + "}";
    }

}
