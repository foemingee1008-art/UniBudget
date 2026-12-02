package my.unibudget.finance;

import my.unibudget.api.ApiResponse;
import my.unibudget.api.JsonViews.DashboardJson;
import my.unibudget.auth.AppUser;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** {@code GET /api/dashboard}: 409 ONBOARDING_REQUIRED until setup is complete. */
@RestController
public class DashboardApiController {

    private final DashboardService dashboard;

    public DashboardApiController(DashboardService dashboard) {
        this.dashboard = dashboard;
    }

    @GetMapping("/api/dashboard")
    public ApiResponse<DashboardJson> dashboard(@AuthenticationPrincipal AppUser user) {
        return ApiResponse.of(DashboardJson.of(dashboard.load(user.id())));
    }
}
