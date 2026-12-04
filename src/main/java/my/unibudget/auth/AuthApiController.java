package my.unibudget.auth;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.Locale;
import my.unibudget.account.AccountService;
import my.unibudget.account.AccountService.UserView;
import my.unibudget.api.ApiResponse;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Authentication (contract v0.1 §03). Supabase Auth issues the tokens; we return them unchanged. */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Auth", description = "Register, sign in, refresh and sign out. Returns Supabase access/refresh tokens.")
public class AuthApiController {

    private static final DefaultBearerTokenResolver BEARER = new DefaultBearerTokenResolver();

    private final SupabaseAuthClient supabase;
    private final AccountService accounts;

    public AuthApiController(SupabaseAuthClient supabase, AccountService accounts) {
        this.supabase = supabase;
        this.accounts = accounts;
    }

    public record RegisterRequest(
            @NotBlank @Size(max = 80) String name,
            @NotBlank @Email @Size(max = 254) String email,
            @NotBlank @Size(min = 8, max = 72, message = "Use 8-72 characters") String password) {
    }

    public record LoginRequest(
            @NotBlank @Email @Size(max = 254) String email,
            @NotBlank @Size(max = 72) String password) {
    }

    public record RefreshRequest(@NotBlank @Size(max = 4096) String refreshToken) {
    }

    public record PasswordResetRequest(@NotBlank @Email @Size(max = 254) String email) {
    }

    /** {@code resetToken} is the 6-digit code from the reset email; {@code email} is the account it was sent to. */
    public record PasswordResetConfirm(
            @NotBlank @Email @Size(max = 254) String email,
            @NotBlank @jakarta.validation.constraints.Pattern(regexp = "[0-9]{6,10}", message = "Enter the code from the email")
            String resetToken,
            @NotBlank @Size(min = 8, max = 72, message = "Use 8-72 characters") String newPassword) {
    }

    public record Acknowledgement(String message) {
    }

    /** Session response: user plus Supabase tokens. {@code expiresIn} is in seconds. */
    public record SessionView(UserView user, String accessToken, String refreshToken, long expiresIn) {
    }

    @PostMapping("/auth/register")
    @ResponseStatus(HttpStatus.CREATED)
    @SecurityRequirements
    @Operation(summary = "Create an account and sign in", description = "409 EMAIL_ALREADY_REGISTERED if the email is taken.")
    public ApiResponse<SessionView> register(@Valid @RequestBody RegisterRequest body) {
        String name = body.name().strip();
        SupabaseAuthClient.Session s = supabase.signUp(normalize(body.email()), body.password(), name);
        UserView user = accounts.ensureAccount(s.userId(), s.email(), name);
        return ApiResponse.of(new SessionView(user, s.accessToken(), s.refreshToken(), s.expiresIn()));
    }

    @PostMapping("/auth/login")
    @SecurityRequirements
    @Operation(summary = "Sign in", description = "Generic 401 INVALID_CREDENTIALS for any wrong email/password.")
    public ApiResponse<SessionView> login(@Valid @RequestBody LoginRequest body) {
        SupabaseAuthClient.Session s = supabase.signIn(normalize(body.email()), body.password());
        UserView user = accounts.ensureAccount(s.userId(), s.email(), s.metadataName());
        return ApiResponse.of(new SessionView(user, s.accessToken(), s.refreshToken(), s.expiresIn()));
    }

    @PostMapping("/auth/refresh")
    @SecurityRequirements
    @Operation(summary = "Get new tokens", description = "Refresh tokens rotate: always store the new refreshToken. "
            + "401 INVALID_REFRESH_TOKEN when revoked or already used.")
    public ApiResponse<SessionView> refresh(@Valid @RequestBody RefreshRequest body) {
        SupabaseAuthClient.Session s = supabase.refresh(body.refreshToken());
        UserView user = accounts.ensureAccount(s.userId(), s.email(), s.metadataName());
        return ApiResponse.of(new SessionView(user, s.accessToken(), s.refreshToken(), s.expiresIn()));
    }

    @PostMapping("/auth/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Sign out", description = "Revokes this session's refresh tokens. The app must also clear local state.")
    public void logout(HttpServletRequest request) {
        // Read the already-verified token from the header: Spring erases credentials after authentication.
        supabase.signOut(BEARER.resolve(request));
    }

    @PostMapping("/auth/password-reset")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @SecurityRequirements
    @Operation(summary = "Email a password-reset code",
            description = "Always 202 with the same message, whether or not the account exists. 429 RATE_LIMITED if asked too often.")
    public ApiResponse<Acknowledgement> requestPasswordReset(@Valid @RequestBody PasswordResetRequest body) {
        try {
            supabase.requestPasswordReset(normalize(body.email()));
        } catch (SupabaseAuthException e) {
            // Only rate limits and outages are reported; anything else would reveal whether the account exists.
            if (e.status() == 429 || e.status() == 503) {
                throw e;
            }
        }
        return ApiResponse.of(new Acknowledgement("If an account exists for this email, we sent a reset code to it."));
    }

    @PostMapping("/auth/password-reset/confirm")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @SecurityRequirements
    @Operation(summary = "Set a new password with the emailed code",
            description = "204 on success; every session of the account is signed out. 422 INVALID_RESET_CODE, WEAK_PASSWORD or SAME_PASSWORD.")
    public void confirmPasswordReset(@Valid @RequestBody PasswordResetConfirm body) {
        supabase.resetPassword(normalize(body.email()), body.resetToken(), body.newPassword());
    }

    @GetMapping("/me")
    @Operation(summary = "Current user", description = "resumeStep is 1-4 while onboarding is incomplete, 0 when complete.")
    public ApiResponse<UserView> me(Authentication authentication) {
        AppUser user = (AppUser) authentication.getPrincipal();
        return ApiResponse.of(accounts.ensureAccount(user.id(), user.email(), null));
    }

    static String normalize(String email) {
        return email.strip().toLowerCase(Locale.ROOT);
    }
}
