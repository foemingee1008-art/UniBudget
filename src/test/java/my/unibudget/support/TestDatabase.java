package my.unibudget.support;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import my.unibudget.config.DatabaseUrlNormalizer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Assumptions;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * A real PostgreSQL for integration tests, migrated with the SAME Flyway scripts as production plus a
 * test-only stub of Supabase's {@code auth.users} (a no-op on a real Supabase project).
 *
 * <p>Source, in order:
 * <ol>
 *   <li>{@code TEST_DATABASE_URL} / {@code TEST_DATABASE_USERNAME} / {@code TEST_DATABASE_PASSWORD}, from the
 *       environment or the project's {@code .env}: the disposable {@code unibudget-test} Supabase project.</li>
 *   <li>Otherwise an embedded PostgreSQL (blocked on machines with Windows Application Control).</li>
 * </ol>
 * SAFETY: refuses to run if the test settings point at the main project ({@code DATABASE_USERNAME}).
 * If no database is available, tests are SKIPPED with a reason, never reported as passing.
 */
public final class TestDatabase {

    private static DataSource dataSource;
    private static String unavailableReason;

    private TestDatabase() {
    }

    public static synchronized DataSource dataSource() {
        if (dataSource == null && unavailableReason == null) {
            Map<String, String> env = settings();
            String url = env.get("TEST_DATABASE_URL");
            try {
                if (url != null && !url.isBlank()) {
                    String user = env.get("TEST_DATABASE_USERNAME");
                    if (user == null || user.isBlank() || user.equals(env.get("DATABASE_USERNAME"))) {
                        throw new IllegalStateException("TEST_DATABASE_USERNAME must be set and differ from the main project");
                    }
                    String jdbcUrl = url.startsWith("jdbc:") ? url : DatabaseUrlNormalizer.convert(url).jdbcUrl();
                    // A small pool: Supabase's free session pooler allows only a few connections at once.
                    com.zaxxer.hikari.HikariConfig pool = new com.zaxxer.hikari.HikariConfig();
                    pool.setJdbcUrl(jdbcUrl);
                    pool.setUsername(user);
                    pool.setPassword(env.get("TEST_DATABASE_PASSWORD"));
                    pool.setMaximumPoolSize(6);
                    pool.setPoolName("unibudget-test");
                    dataSource = new com.zaxxer.hikari.HikariDataSource(pool);
                } else {
                    dataSource = EmbeddedPostgres.builder().start().getPostgresDatabase();
                }
                Flyway.configure()
                        .dataSource(dataSource)
                        .locations("classpath:db/testsupport", "classpath:db/migration")
                        .defaultSchema("flyway_meta")
                        .schemas("flyway_meta")
                        .createSchemas(true)
                        .load()
                        .migrate();
            } catch (Exception e) {
                dataSource = null;
                // Only the exception type: messages can contain connection details.
                unavailableReason = "No test PostgreSQL available (" + rootType(e)
                        + "). Configure TEST_DATABASE_* in .env to run these tests.";
            }
        }
        Assumptions.assumeTrue(dataSource != null, unavailableReason);
        return dataSource;
    }

    public static JdbcClient jdbc() {
        return JdbcClient.create(dataSource());
    }

    public static TransactionTemplate tx() {
        return new TransactionTemplate(new DataSourceTransactionManager(dataSource()));
    }

    /** A fresh auth user + application account (users + financial_profiles at revision 0). */
    public static UUID newAccount() {
        UUID id = UUID.randomUUID();
        JdbcClient jdbc = jdbc();
        String email = id + "@test.invalid";
        jdbc.sql("insert into auth.users (id, email) values (:id, :e)").param("id", id).param("e", email).update();
        jdbc.sql("insert into users (id, email, email_key, name) values (:id, :e, :e, 'Test')")
                .param("id", id).param("e", email).update();
        jdbc.sql("insert into financial_profiles (user_id) values (:id)").param("id", id).update();
        return id;
    }

    /** Environment variables, falling back to the project's .env file. */
    static Map<String, String> settings() {
        Map<String, String> map = new HashMap<>();
        Path dotEnv = Path.of(".env");
        if (Files.exists(dotEnv)) {
            try {
                for (String line : Files.readAllLines(dotEnv, StandardCharsets.UTF_8)) {
                    int i = line.indexOf('=');
                    if (i > 0 && !line.stripLeading().startsWith("#")) {
                        map.put(line.substring(0, i).strip(), line.substring(i + 1).strip());
                    }
                }
            } catch (IOException e) {
                // ignore: fall back to environment only
            }
        }
        for (String k : new String[] {"TEST_DATABASE_URL", "TEST_DATABASE_USERNAME", "TEST_DATABASE_PASSWORD",
                "DATABASE_USERNAME"}) {
            String v = System.getenv(k);
            if (v != null && !v.isBlank()) {
                map.put(k, v);
            }
        }
        return map;
    }

    private static String rootType(Throwable e) {
        Throwable t = e;
        String sqlState = null;
        while (t.getCause() != null) {
            if (t instanceof java.sql.SQLException s && s.getSQLState() != null) {
                sqlState = s.getSQLState();
            }
            t = t.getCause();
        }
        if (t instanceof java.sql.SQLException s && s.getSQLState() != null) {
            sqlState = s.getSQLState();
        }
        return t.getClass().getSimpleName() + (sqlState == null ? "" : " SQLState " + sqlState);
    }
}
