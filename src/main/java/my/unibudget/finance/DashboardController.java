package my.unibudget.finance;

import my.unibudget.auth.AppUser;
import my.unibudget.draft.DraftService;
import my.unibudget.goal.GoalService;
import my.unibudget.profile.ProfileService;
import my.unibudget.transaction.TransactionService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

/** Home screen: balance, planned funds, flexible balance, breakdown and recent confirmed transactions. */
@Controller
public class DashboardController {

    static final int RECENT_COUNT = 5;

    private final SummaryService summaries;
    private final TransactionService transactions;
    private final GoalService goals;
    private final DraftService drafts;
    private final ProfileService profiles;

    public DashboardController(SummaryService summaries, TransactionService transactions, GoalService goals,
                               DraftService drafts, ProfileService profiles) {
        this.summaries = summaries;
        this.transactions = transactions;
        this.goals = goals;
        this.drafts = drafts;
        this.profiles = profiles;
    }

    @GetMapping("/")
    public String dashboard(@AuthenticationPrincipal AppUser user, Model model) {
        model.addAttribute("profile", profiles.get(user.id()));
        model.addAttribute("summary", summaries.summaryFor(user.id()));
        model.addAttribute("recent", transactions.recent(user.id(), RECENT_COUNT));
        model.addAttribute("goals", goals.list(user.id()));
        model.addAttribute("pendingDrafts", drafts.pending(user.id()).size());
        return "dashboard";
    }
}
