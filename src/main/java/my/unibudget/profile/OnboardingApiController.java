package my.unibudget.profile;

import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import my.unibudget.api.ApiResponse;
import my.unibudget.api.JsonViews.DashboardJson;
import my.unibudget.auth.AppUser;
import my.unibudget.finance.DashboardService;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** {@code POST /api/onboarding}: profile + optional first goal, saved atomically. Returns the new dashboard. */
@RestController
public class OnboardingApiController {

    private final OnboardingService onboarding;
    private final DashboardService dashboard;

    public OnboardingApiController(OnboardingService onboarding, DashboardService dashboard) {
        this.onboarding = onboarding;
        this.dashboard = dashboard;
    }

    @PostMapping("/api/onboarding")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<DashboardJson> complete(@AuthenticationPrincipal AppUser user,
                                               @Valid @RequestBody OnboardingRequest body, HttpSession session) {
        onboarding.complete(user.id(), body, body.getGoal());
        session.setAttribute(OnboardingInterceptor.SESSION_FLAG, true);
        return ApiResponse.of(DashboardJson.of(dashboard.load(user.id())));
    }
}
