package my.unibudget.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.UUID;
import my.unibudget.account.AccountService;
import my.unibudget.account.AccountService.UserView;
import my.unibudget.auth.AuthApiController;
import my.unibudget.auth.SupabaseAuthClient;
import my.unibudget.auth.SupabaseAuthException;
import my.unibudget.config.SecurityConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Answers;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * HTTP contract (v0.1 §02–03) through the REAL security filter chain: Bearer tokens, the error envelope with
 * requestId, status codes, and that the user id always comes from the verified token.
 */
@WebMvcTest(controllers = {AuthApiController.class, HealthController.class})
@Import({SecurityConfig.class, RequestIds.class})
class AuthApiContractTest {

    static final UUID USER = UUID.randomUUID();

    @Autowired MockMvc mvc;
    @MockitoBean JwtDecoder decoder;
    @MockitoBean SupabaseAuthClient supabase;
    @MockitoBean AccountService accounts;
    @MockitoBean(answers = Answers.RETURNS_DEEP_STUBS) JdbcClient jdbc;

    @BeforeEach
    void tokens() {
        when(decoder.decode("good-token")).thenReturn(Jwt.withTokenValue("good-token")
                .header("alg", "ES256").subject(USER.toString()).claim("email", "student@test.invalid")
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(900)).build());
        when(decoder.decode("bad-token")).thenThrow(new BadJwtException("bad signature"));
    }

    static SupabaseAuthClient.Session session() {
        return new SupabaseAuthClient.Session("access-1", "refresh-1", 3600, USER, "student@test.invalid", "Darren");
    }

    static UserView user(boolean onboarded) {
        return new UserView(USER, "Darren", "student@test.invalid", onboarded, onboarded ? 0 : 1);
    }

    @Test
    void healthIsPublicAndCarriesRequestId() throws Exception {
        when(jdbc.sql("select 1").query(Integer.class).single()).thenReturn(1);
        mvc.perform(get("/api/v1/health"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Request-Id", org.hamcrest.Matchers.startsWith("req_")))
                .andExpect(jsonPath("$.data.status").value("ok"))
                .andExpect(jsonPath("$.revision").doesNotExist());
    }

    @Test
    void privateRouteWithoutTokenIs401Envelope() throws Exception {
        mvc.perform(get("/api/v1/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("UNAUTHENTICATED"))
                .andExpect(jsonPath("$.error.requestId").value(org.hamcrest.Matchers.startsWith("req_")))
                .andExpect(jsonPath("$.error.fieldErrors").isMap());
        verifyNoInteractions(accounts);
    }

    @Test
    void invalidTokenIs401() throws Exception {
        mvc.perform(get("/api/v1/me").header("Authorization", "Bearer bad-token"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("UNAUTHENTICATED"));
        verifyNoInteractions(accounts);
    }

    @Test
    void meUsesTheUserIdFromTheVerifiedToken() throws Exception {
        when(accounts.ensureAccount(eq(USER), any(), isNull())).thenReturn(user(false));
        mvc.perform(get("/api/v1/me").header("Authorization", "Bearer good-token")
                        .param("userId", UUID.randomUUID().toString()))   // a client-supplied id is ignored
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(USER.toString()))
                .andExpect(jsonPath("$.data.onboardingComplete").value(false))
                .andExpect(jsonPath("$.data.resumeStep").value(1));
        verify(accounts).ensureAccount(eq(USER), eq("student@test.invalid"), isNull());
    }

    @Test
    void registerReturnsSessionAndCreatesAccount() throws Exception {
        when(supabase.signUp("darren@test.invalid", "correct-horse", "Darren")).thenReturn(session());
        when(accounts.ensureAccount(USER, "student@test.invalid", "Darren")).thenReturn(user(false));
        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\" Darren \",\"email\":\"Darren@Test.invalid\",\"password\":\"correct-horse\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.accessToken").value("access-1"))
                .andExpect(jsonPath("$.data.refreshToken").value("refresh-1"))
                .andExpect(jsonPath("$.data.expiresIn").value(3600))
                .andExpect(jsonPath("$.data.user.name").value("Darren"))
                .andExpect(jsonPath("$.data.user.resumeStep").value(1));
    }

    @Test
    void registerValidationIs422WithFieldErrors() throws Exception {
        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"\",\"email\":\"not-an-email\",\"password\":\"short\"}"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.error.fieldErrors.name").exists())
                .andExpect(jsonPath("$.error.fieldErrors.email").exists())
                .andExpect(jsonPath("$.error.fieldErrors.password").exists());
        verifyNoInteractions(supabase);
    }

    @Test
    void duplicateEmailIs409() throws Exception {
        when(supabase.signUp(any(), any(), any())).thenThrow(
                new SupabaseAuthException(409, "EMAIL_ALREADY_REGISTERED", "An account with this email already exists."));
        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"D\",\"email\":\"d@test.invalid\",\"password\":\"long-enough\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("EMAIL_ALREADY_REGISTERED"));
    }

    @Test
    void wrongPasswordIsGeneric401() throws Exception {
        when(supabase.signIn(any(), any())).thenThrow(
                new SupabaseAuthException(401, "INVALID_CREDENTIALS", "Incorrect email or password."));
        mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"d@test.invalid\",\"password\":\"wrong-password\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("INVALID_CREDENTIALS"))
                .andExpect(jsonPath("$.error.message").value("Incorrect email or password."));
    }

    @Test
    void malformedJsonIs400() throws Exception {
        mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON).content("{nope"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("MALFORMED_REQUEST"));
    }

    @Test
    void refreshWithRevokedTokenIs401() throws Exception {
        when(supabase.refresh("old")).thenThrow(
                new SupabaseAuthException(401, "INVALID_REFRESH_TOKEN", "Your session has ended. Please sign in again."));
        mvc.perform(post("/api/v1/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"old\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("INVALID_REFRESH_TOKEN"));
    }

    @Test
    void logoutRevokesThisSessionsToken() throws Exception {
        mvc.perform(post("/api/v1/auth/logout").header("Authorization", "Bearer good-token"))
                .andExpect(status().isNoContent());
        verify(supabase).signOut("good-token");
    }

    @Test
    void logoutWithoutTokenIs401() throws Exception {
        mvc.perform(post("/api/v1/auth/logout")).andExpect(status().isUnauthorized());
        verifyNoInteractions(supabase);
    }

    @Test
    void unknownRouteIs404Envelope() throws Exception {
        mvc.perform(get("/api/v1/nope").header("Authorization", "Bearer good-token"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("NOT_FOUND"));
    }

    @Test
    void passwordResetRequestIsAlways202AndGeneric() throws Exception {
        mvc.perform(post("/api/v1/auth/password-reset").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"Student@Test.invalid\"}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.message").value("If an account exists for this email, we sent a reset code to it."));
        verify(supabase).requestPasswordReset("student@test.invalid");

        // An unknown account looks exactly the same (no account discovery).
        doThrow(new SupabaseAuthException(401, "INVALID_CREDENTIALS", "x"))
                .when(supabase).requestPasswordReset("nobody@test.invalid");
        mvc.perform(post("/api/v1/auth/password-reset").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"nobody@test.invalid\"}"))
                .andExpect(status().isAccepted());

        // Rate limits are reported.
        doThrow(new SupabaseAuthException(429, "RATE_LIMITED", "Too many attempts."))
                .when(supabase).requestPasswordReset("busy@test.invalid");
        mvc.perform(post("/api/v1/auth/password-reset").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"busy@test.invalid\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.error.code").value("RATE_LIMITED"));
    }

    @Test
    void passwordResetConfirmSetsTheNewPassword() throws Exception {
        mvc.perform(post("/api/v1/auth/password-reset/confirm").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"Student@Test.invalid\",\"resetToken\":\"123456\",\"newPassword\":\"new-correct-horse\"}"))
                .andExpect(status().isNoContent());
        verify(supabase).resetPassword("student@test.invalid", "123456", "new-correct-horse");
    }

    @Test
    void passwordResetConfirmRejectsBadInput() throws Exception {
        mvc.perform(post("/api/v1/auth/password-reset/confirm").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"student@test.invalid\",\"resetToken\":\"12ab\",\"newPassword\":\"short\"}"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.error.fieldErrors.resetToken").exists())
                .andExpect(jsonPath("$.error.fieldErrors.newPassword").exists());
        verifyNoInteractions(supabase);

        doThrow(new SupabaseAuthException(422, "INVALID_RESET_CODE", "This code is wrong or has expired."))
                .when(supabase).resetPassword(any(), eq("000000"), any());
        mvc.perform(post("/api/v1/auth/password-reset/confirm").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"student@test.invalid\",\"resetToken\":\"000000\",\"newPassword\":\"new-correct-horse\"}"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.error.code").value("INVALID_RESET_CODE"));
    }
}
