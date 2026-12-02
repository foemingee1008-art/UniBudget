package my.unibudget.config;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/**
 * Accepts {@code DATABASE_URL} in either JDBC form ({@code jdbc:postgresql://host:5432/postgres}) or the
 * {@code postgresql://user:password@host:5432/postgres} form that Supabase and most hosts hand out.
 * The second form is converted to JDBC; its user/password are used only when DATABASE_USERNAME /
 * DATABASE_PASSWORD are not set. Nothing is logged.
 */
public class DatabaseUrlNormalizer implements EnvironmentPostProcessor, Ordered {

    @Override
    public int getOrder() {
        // After config data (application.yml and the .env import) has been loaded.
        return Ordered.LOWEST_PRECEDENCE;
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment env, SpringApplication application) {
        String url = env.getProperty("DATABASE_URL");
        if (url == null || url.isBlank() || url.strip().startsWith("jdbc:")) {
            return;
        }
        Converted c = convert(url.strip());
        Map<String, Object> props = new HashMap<>();
        props.put("spring.datasource.url", c.jdbcUrl());
        if (isBlank(env.getProperty("DATABASE_USERNAME")) && c.username() != null) {
            props.put("spring.datasource.username", c.username());
        }
        if (isBlank(env.getProperty("DATABASE_PASSWORD")) && c.password() != null) {
            props.put("spring.datasource.password", c.password());
        }
        env.getPropertySources().addFirst(new MapPropertySource("unibudgetDatabaseUrl", props));
    }

    record Converted(String jdbcUrl, String username, String password) {
    }

    /** @throws IllegalArgumentException if the URL is not a postgres(ql):// URL */
    static Converted convert(String url) {
        URI uri = URI.create(url);
        if (!"postgresql".equals(uri.getScheme()) && !"postgres".equals(uri.getScheme())) {
            throw new IllegalArgumentException("DATABASE_URL must start with jdbc:postgresql:// or postgresql://");
        }
        int port = uri.getPort() == -1 ? 5432 : uri.getPort();
        String path = uri.getRawPath() == null || uri.getRawPath().isBlank() ? "/postgres" : uri.getRawPath();
        String query = uri.getRawQuery() == null ? "sslmode=require"
                : uri.getRawQuery().contains("sslmode=") ? uri.getRawQuery() : uri.getRawQuery() + "&sslmode=require";
        String jdbc = "jdbc:postgresql://" + uri.getHost() + ":" + port + path + "?" + query;
        String user = null;
        String password = null;
        if (uri.getRawUserInfo() != null) {
            String[] parts = uri.getRawUserInfo().split(":", 2);
            user = decode(parts[0]);
            password = parts.length > 1 ? decode(parts[1]) : null;
        }
        return new Converted(jdbc, user, password);
    }

    private static String decode(String s) {
        return URLDecoder.decode(s, StandardCharsets.UTF_8);
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
