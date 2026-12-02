package my.unibudget.config;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandlerImpl;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.AnyRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

/**
 * Session-based security for both the test-only pages and the JSON API. Passwords are checked by Supabase
 * Auth; Spring Security only holds the resulting session, requires sign-in, and enforces CSRF.
 *
 * <p>CSRF: the token is in a JavaScript-readable {@code XSRF-TOKEN} cookie and must be sent back in the
 * {@code X-XSRF-TOKEN} header (or the {@code _csrf} form field on the test pages). Both the raw cookie value
 * and the masked value from {@code GET /api/auth/csrf} are accepted; see {@link FlexibleCsrfTokenRequestHandler}.
 */
@Configuration
public class SecurityConfig {

    private static final RequestMatcher API = PathPatternRequestMatcher.withDefaults().matcher("/api/**");

    @Bean
    public SecurityContextRepository securityContextRepository() {
        return new HttpSessionSecurityContextRepository();
    }

    /** No local user store: prevents Spring Boot from creating a default user with a generated password. */
    @Bean
    public UserDetailsService noLocalUsers() {
        return username -> {
            throw new UsernameNotFoundException("Local users are not supported");
        };
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http, SecurityContextRepository repository)
            throws Exception {
        http
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/login", "/signup", "/css/**", "/js/**", "/img/**", "/favicon.ico", "/error",
                                "/api/auth/csrf", "/api/auth/login", "/api/auth/signup")
                        .permitAll()
                        .anyRequest().authenticated())
                .securityContext(c -> c.securityContextRepository(repository))
                .csrf(csrf -> csrf
                        .csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse())
                        .csrfTokenRequestHandler(new FlexibleCsrfTokenRequestHandler()))
                .exceptionHandling(e -> e
                        .defaultAuthenticationEntryPointFor((req, res, ex) -> writeJson(res,
                                HttpServletResponse.SC_UNAUTHORIZED, "UNAUTHENTICATED", "Please sign in."), API)
                        .defaultAccessDeniedHandlerFor((req, res, ex) -> writeJson(res,
                                HttpServletResponse.SC_FORBIDDEN, "FORBIDDEN",
                                "Request rejected. Refresh the CSRF token and try again."), API)
                        // Pages: the normal 403 error page. Without this, the API handler would apply everywhere.
                        .defaultAccessDeniedHandlerFor(new AccessDeniedHandlerImpl(), AnyRequestMatcher.INSTANCE)
                        // Pages: redirect to the login page. Registered after the API mapping, which wins first.
                        .defaultAuthenticationEntryPointFor(new LoginUrlAuthenticationEntryPoint("/login"),
                                AnyRequestMatcher.INSTANCE))
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(logout -> logout
                        .logoutUrl("/logout")
                        .logoutSuccessUrl("/login?signedOut")
                        .invalidateHttpSession(true)
                        .deleteCookies("JSESSIONID"))
                .headers(headers -> headers
                        .contentSecurityPolicy(csp -> csp.policyDirectives(
                                "default-src 'self'; img-src 'self' data:; style-src 'self'; script-src 'self';"
                                        + " form-action 'self'; frame-ancestors 'none'; base-uri 'self'")));
        return http.build();
    }

    private static void writeJson(HttpServletResponse res, int status, String code, String message)
            throws java.io.IOException {
        res.setStatus(status);
        res.setContentType(MediaType.APPLICATION_JSON_VALUE);
        res.getWriter().write("{\"error\":{\"code\":\"" + code + "\",\"message\":\"" + message + "\",\"fields\":{}}}");
    }
}
