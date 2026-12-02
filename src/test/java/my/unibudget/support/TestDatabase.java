package my.unibudget.support;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Assumptions;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * A real PostgreSQL for integration tests, migrated with the SAME Flyway scripts as Supabase plus a test-only
 * stub of Supabase's {@code auth.users}.
 *
 * <p>Source, in order:
 * <ol>
 *   <li>{@code TEST_DATABASE_URL} (+ {@code TEST_DATABASE_USERNAME}/{@code TEST_DATABASE_PASSWORD}): an
 *       empty, disposable PostgreSQL. Never point this at Supabase or any database with real data.</li>
 *   <li>Otherwise an embedded PostgreSQL started inside the JVM (no Docker).</li>
 * </ol>
 * If neither is available (e.g. Windows Application Control blocks the embedded binary), the tests are
 * SKIPPED with a clear reason rather than reported as passing.
 */
public final class TestDatabase {

    private static DataSource dataSource;
    private static String unavailableReason;

    private TestDatabase() {
    }

    public static synchronized DataSource dataSource() {
        if (dataSource == null && unavailableReason == null) {
            try {
                String url = System.getenv("TEST_DATABASE_URL");
                if (url != null && !url.isBlank()) {
                    dataSource = new DriverManagerDataSource(url, System.getenv("TEST_DATABASE_USERNAME"),
                            System.getenv("TEST_DATABASE_PASSWORD"));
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
                unavailableReason = "No test PostgreSQL available (" + rootMessage(e)
                        + "). Set TEST_DATABASE_URL to a disposable database to run these tests.";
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
        jdbc.sql("insert into auth.users (id, email) values (:id, :e)").param("id", id).param("e", id + "@test.invalid").update();
        jdbc.sql("insert into users (id, email, email_key, name) values (:id, :e, :e, 'Test')")
                .param("id", id).param("e", id + "@test.invalid").update();
        jdbc.sql("insert into financial_profiles (user_id) values (:id)").param("id", id).update();
        return id;
    }

    private static String rootMessage(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null) {
            t = t.getCause();
        }
        return t.getMessage();
    }
}
