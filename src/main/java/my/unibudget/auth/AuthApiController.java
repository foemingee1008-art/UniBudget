package my.unibudget.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.util.Map;
import my.unibudget.api.ApiResponse;
import my.unibudget.api.JsonViews.MeJson;
import my.unibudget.profile.ProfileService;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * JSON sign-up / sign-in / sign-out. Authentication is a server session cookie; every POST must send the
 * CSRF token from {@code GET /api/auth/csrf} (also set in the {@code XSRF-TOKEN} cookie) in the
 * {@code X-XSRF-TOKEN} header.
 */
@RestController
@RequestMapping("/api/auth")
public class AuthApiController {

    private final SupabaseAuthClient supabase;
    private final SessionAuthenticator sessions;
    private final ProfileService profiles;

    public AuthApiController(SupabaseAuthClient supabase, SessionAuthenticator sessions, ProfileService profiles) {
        this.supabase = supabase;
        this.sessions = sessions;
        this.profiles = profiles;
    }

    /** Returns the CSRF token and sets the XSRF-TOKEN cookie. Call once before the first POST. */
    @GetMapping("/csrf")
    public ApiResponse<Map<String, String>> csrf(CsrfToken token) {
        return ApiResponse.of(Map.of("headerName", token.getHeaderName(), "token", token.getToken()));
    }

    @GetMapping("/me")
    public ApiResponse<MeJson> me(@AuthenticationPrincipal AppUser user) {
        return ApiResponse.of(new MeJson(user.id(), user.email(), profiles.isOnboarded(user.id())));
    }

    @PostMapping("/signup")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<MeJson> signup(@Valid @RequestBody CredentialsForm body,
                                      HttpServletRequest request, HttpServletResponse response) {
        AppUser user = supabase.signUp(body.getEmail(), body.getPassword());
        sessions.signIn(user, request, response);
        return ApiResponse.of(new MeJson(user.id(), user.email(), false));
    }

    @PostMapping("/login")
    public ApiResponse<MeJson> login(@Valid @RequestBody CredentialsForm body,
                                     HttpServletRequest request, HttpServletResponse response) {
        AppUser user = supabase.signIn(body.getEmail(), body.getPassword());
        sessions.signIn(user, request, response);
        return ApiResponse.of(new MeJson(user.id(), user.email(), profiles.isOnboarded(user.id())));
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(HttpServletRequest request) {
        sessions.signOut(request);
    }
}
