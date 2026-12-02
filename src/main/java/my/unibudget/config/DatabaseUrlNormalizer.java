package my.unibudget.config;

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

    public record Converted(String jdbcUrl, String username, String password) {
    }

    /**
     * Parses {@code postgres(ql)://user:password@host:port/db?query}. Credentials may contain characters such as
     * {@code @ / ? #} (Supabase-generated passwords do), so the host is taken after the LAST {@code @}.
     *
     * @throws IllegalArgumentException if the URL is not a postgres(ql):// URL (message never includes the URL)
     */
    public static Converted convert(String url) {
        String rest;
        if (url.startsWith("postgresql://")) {
            rest = url.substring("postgresql://".length());
        } else if (url.startsWith("postgres://")) {
            rest = url.substring("postgres://".length());
        } else {
            throw new IllegalArgumentException("DATABASE_URL must start with jdbc:postgresql:// or postgresql://");
        }
        int at = rest.lastIndexOf('@');
        String credentials = at >= 0 ? rest.substring(0, at) : null;
        String hostPart = at >= 0 ? rest.substring(at + 1) : rest;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("^([A-Za-z0-9.-]+)(?::(\\d+))?(/[A-Za-z0-9_]*)?(?:\\?(.*))?$").matcher(hostPart);
        if (!m.matches()) {
            throw new IllegalArgumentException("DATABASE_URL host part is not valid");
        }
        String port = m.group(2) == null ? "5432" : m.group(2);
        String path = m.group(3) == null || m.group(3).length() <= 1 ? "/postgres" : m.group(3);
        String query = m.group(4) == null || m.group(4).isBlank() ? "sslmode=require"
                : m.group(4).contains("sslmode=") ? m.group(4) : m.group(4) + "&sslmode=require";
        String user = null;
        String password = null;
        if (credentials != null) {
            int colon = credentials.indexOf(':');
            user = decode(colon >= 0 ? credentials.substring(0, colon) : credentials);
            password = colon >= 0 ? decode(credentials.substring(colon + 1)) : null;
        }
        return new Converted("jdbc:postgresql://" + m.group(1) + ":" + port + path + "?" + query, user, password);
    }

    private static String decode(String s) {
        return URLDecoder.decode(s, StandardCharsets.UTF_8);
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
