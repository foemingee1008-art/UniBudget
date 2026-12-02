package my.unibudget.finance;

import my.unibudget.auth.AppUser;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

/** TEST-ONLY home page. Same data as {@code GET /api/dashboard}. */
@Controller
public class DashboardController {

    private final DashboardService dashboard;

    public DashboardController(DashboardService dashboard) {
        this.dashboard = dashboard;
    }

    @GetMapping("/")
    public String dashboard(@AuthenticationPrincipal AppUser user, Model model) {
        DashboardService.DashboardView view = dashboard.load(user.id());
        model.addAttribute("profile", view.profile());
        model.addAttribute("summary", view.summary());
        model.addAttribute("goals", view.goals());
        model.addAttribute("recent", view.recentTransactions());
        model.addAttribute("pendingDrafts", view.pendingDraftCount());
        return "dashboard";
    }
}
