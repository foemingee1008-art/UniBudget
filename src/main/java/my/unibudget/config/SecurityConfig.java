package my.unibudget.config;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import my.unibudget.api.ApiError;
import my.unibudget.api.RequestIds;
import my.unibudget.auth.AppUser;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.converter.Converter;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import tools.jackson.databind.json.JsonMapper;

/**
 * Stateless Bearer-token security (contract v0.1 §02–03). The Flutter app sends Supabase's access token in
 * {@code Authorization: Bearer ...}; we verify its ES256 signature against Supabase's public keys (JWKS), its
 * issuer, its audience ("authenticated") and its expiry. The user id is the token's {@code sub} claim; a
 * client-supplied user id is never trusted. No sessions, cookies or CSRF (Bearer tokens are not sent
 * automatically by browsers, so CSRF does not apply).
 */
@Configuration
public class SecurityConfig {

    /** Routes that work without a token. */
    static final String[] PUBLIC = {
            "/api/v1/health", "/api/v1/capabilities",
            "/api/v1/auth/register", "/api/v1/auth/login", "/api/v1/auth/refresh",
            "/api/v1/auth/password-reset", "/api/v1/auth/password-reset/confirm",
            "/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs", "/v3/api-docs/**",
            "/error"
    };

    @Bean
    public JwtDecoder jwtDecoder(AppProperties properties) {
        String authBase = properties.supabase().url() + "/auth/v1";
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(authBase + "/.well-known/jwks.json")
                .jwsAlgorithm(SignatureAlgorithm.ES256)
                .build();
        decoder.setJwtValidator(validator(authBase));
        return decoder;
    }

    static OAuth2TokenValidator<Jwt> validator(String issuer) {
        return new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(issuer),
                new JwtClaimValidator<List<String>>("aud", aud -> aud != null && aud.contains("authenticated")),
                new JwtClaimValidator<String>("sub", sub -> sub != null && isUuid(sub)));
    }

    /** Turns a verified token into the signed-in {@link AppUser}. */
    static Converter<Jwt, AbstractAuthenticationToken> toAppUser() {
        return jwt -> UsernamePasswordAuthenticationToken.authenticated(
                new AppUser(UUID.fromString(jwt.getSubject()), jwt.getClaimAsString("email")),
                jwt, List.of(new SimpleGrantedAuthority("ROLE_STUDENT")));
    }

    /** No local user store: stops Spring Boot creating a default user with a generated password. */
    @Bean
    public UserDetailsService noLocalUsers() {
        return username -> {
            throw new UsernameNotFoundException("Local users are not supported");
        };
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http, JsonMapper json) throws Exception {
        http
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(PUBLIC).permitAll()
                        .anyRequest().authenticated())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .oauth2ResourceServer(o -> o
                        .jwt(j -> j.jwtAuthenticationConverter(toAppUser()))
                        .authenticationEntryPoint((req, res, ex) -> write(json, req, res, 401,
                                "UNAUTHENTICATED", "Sign in again: the access token is missing, invalid or expired.")))
                .exceptionHandling(e -> e
                        .authenticationEntryPoint((req, res, ex) -> write(json, req, res, 401,
                                "UNAUTHENTICATED", "Sign in again: the access token is missing, invalid or expired."))
                        .accessDeniedHandler((req, res, ex) -> write(json, req, res, 403,
                                "FORBIDDEN", "This operation is not allowed.")))
                .headers(h -> h.contentSecurityPolicy(csp -> csp.policyDirectives(
                        "default-src 'self'; img-src 'self' data:; style-src 'self' 'unsafe-inline';"
                                + " script-src 'self'; frame-ancestors 'none'")));
        return http.build();
    }

    private static void write(JsonMapper json, HttpServletRequest req, HttpServletResponse res, int status,
                              String code, String message) throws IOException {
        res.setStatus(status);
        res.setContentType(MediaType.APPLICATION_JSON_VALUE);
        res.getWriter().write(json.writeValueAsString(ApiError.of(code, message, RequestIds.of(req))));
    }

    private static boolean isUuid(String s) {
        try {
            UUID.fromString(s);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
