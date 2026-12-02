package my.unibudget.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class DatabaseUrlNormalizerTest {

    @Test
    void convertsSupabasePoolerUri() {
        var c = DatabaseUrlNormalizer.convert(
                "postgresql://postgres.abc123:p%40ss%3Aword@aws-0-ap-southeast-1.pooler.supabase.com:5432/postgres");
        assertThat(c.jdbcUrl()).isEqualTo(
                "jdbc:postgresql://aws-0-ap-southeast-1.pooler.supabase.com:5432/postgres?sslmode=require");
        assertThat(c.username()).isEqualTo("postgres.abc123");
        assertThat(c.password()).isEqualTo("p@ss:word");
    }

    @Test
    void keepsExistingQueryAndDefaultsPort() {
        var c = DatabaseUrlNormalizer.convert("postgres://u:p@db.example.com/app?sslmode=disable");
        assertThat(c.jdbcUrl()).isEqualTo("jdbc:postgresql://db.example.com:5432/app?sslmode=disable");
    }

    @Test
    void passwordMayContainUrlSpecialCharacters() {
        var c = DatabaseUrlNormalizer.convert(
                "postgresql://postgres.ref:ab/c?d#e@f@aws-1-ap-southeast-1.pooler.supabase.com:5432/postgres");
        assertThat(c.jdbcUrl()).isEqualTo(
                "jdbc:postgresql://aws-1-ap-southeast-1.pooler.supabase.com:5432/postgres?sslmode=require");
        assertThat(c.username()).isEqualTo("postgres.ref");
        assertThat(c.password()).isEqualTo("ab/c?d#e@f");
    }

    @Test
    void rejectsOtherSchemes() {
        assertThatThrownBy(() -> DatabaseUrlNormalizer.convert("mysql://u:p@h/db"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
