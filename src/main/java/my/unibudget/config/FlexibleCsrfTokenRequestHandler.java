package my.unibudget.config;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.function.Supplier;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.csrf.CsrfTokenRequestHandler;
import org.springframework.security.web.csrf.XorCsrfTokenRequestAttributeHandler;

/**
 * Accepts the CSRF token in either form a frontend may hold:
 * <ul>
 *   <li>the raw value from the {@code XSRF-TOKEN} cookie (typical for SPA libraries such as Axios), or</li>
 *   <li>the masked value returned by {@code GET /api/auth/csrf} or rendered into page forms.</li>
 * </ul>
 * Tokens handed out by the server are always masked (BREACH protection). Comparison is constant-time.
 */
final class FlexibleCsrfTokenRequestHandler implements CsrfTokenRequestHandler {

    private final CsrfTokenRequestAttributeHandler plain = new CsrfTokenRequestAttributeHandler();
    private final XorCsrfTokenRequestAttributeHandler xor = new XorCsrfTokenRequestAttributeHandler();

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response, Supplier<CsrfToken> csrfToken) {
        xor.handle(request, response, csrfToken);
    }

    @Override
    public String resolveCsrfTokenValue(HttpServletRequest request, CsrfToken csrfToken) {
        String sent = plain.resolveCsrfTokenValue(request, csrfToken);
        if (sent != null && MessageDigest.isEqual(
                sent.getBytes(StandardCharsets.UTF_8), csrfToken.getToken().getBytes(StandardCharsets.UTF_8))) {
            return sent;
        }
        return xor.resolveCsrfTokenValue(request, csrfToken);
    }
}
