package my.unibudget.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.DefaultCsrfToken;

/** A frontend may send the raw cookie token or the masked token from GET /api/auth/csrf; both must work. */
class FlexibleCsrfTokenRequestHandlerTest {

    final FlexibleCsrfTokenRequestHandler handler = new FlexibleCsrfTokenRequestHandler();
    final CsrfToken token = new DefaultCsrfToken("X-XSRF-TOKEN", "_csrf", "raw-token-value-1234");

    String maskedTokenHandedOut() {
        MockHttpServletRequest req = new MockHttpServletRequest();
        handler.handle(req, new MockHttpServletResponse(), () -> token);
        return ((CsrfToken) req.getAttribute(CsrfToken.class.getName())).getToken();
    }

    String resolveHeader(String value) {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/onboarding");
        req.addHeader("X-XSRF-TOKEN", value);
        return handler.resolveCsrfTokenValue(req, token);
    }

    @Test
    void handedOutTokenIsMasked() {
        assertThat(maskedTokenHandedOut()).isNotEqualTo(token.getToken());
    }

    @Test
    void acceptsRawCookieValue() {
        assertThat(resolveHeader("raw-token-value-1234")).isEqualTo(token.getToken());
    }

    @Test
    void acceptsMaskedEndpointValue() {
        assertThat(resolveHeader(maskedTokenHandedOut())).isEqualTo(token.getToken());
    }

    @Test
    void rejectsWrongValue() {
        assertThat(resolveHeader("not-the-token")).isNotEqualTo(token.getToken());
    }

    @Test
    void acceptsMaskedFormField() {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/login");
        req.setParameter("_csrf", maskedTokenHandedOut());
        assertThat(handler.resolveCsrfTokenValue(req, token)).isEqualTo(token.getToken());
    }
}
