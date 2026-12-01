package my.unibudget.profile;

import jakarta.validation.Valid;
import my.unibudget.auth.AppUser;
import my.unibudget.finance.FinancialSummary;
import my.unibudget.finance.SummaryService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * Edit the financial profile. The balance field is pre-filled with the live balance; saving re-bases it
 * to today (see {@link ProfileService}).
 */
@Controller
public class SettingsController {

    private final ProfileService profiles;
    private final SummaryService summaries;

    public SettingsController(ProfileService profiles, SummaryService summaries) {
        this.profiles = profiles;
        this.summaries = summaries;
    }

    @GetMapping("/settings")
    public String form(@AuthenticationPrincipal AppUser user, Model model) {
        FinancialProfile p = profiles.get(user.id());
        FinancialSummary s = summaries.summaryFor(user.id());
        ProfileForm form = new ProfileForm();
        form.setDisplayName(p.displayName());
        form.setCurrentBalance(s.currentBalance().isNegative() ? "0.00" : s.currentBalance().toInputString());
        form.setExpectedMonthlyIncome(p.expectedMonthlyIncome().toInputString());
        form.setEssentialBudget(s.remainingEssential().toInputString());
        form.setEmergencyReserve(p.emergencyReserve().toInputString());
        model.addAttribute("form", form);
        model.addAttribute("email", user.email());
        return "settings";
    }

    @PostMapping("/settings")
    public String save(@AuthenticationPrincipal AppUser user, @Valid @ModelAttribute("form") ProfileForm form,
                       BindingResult errors, Model model, RedirectAttributes flash) {
        if (errors.hasErrors()) {
            model.addAttribute("email", user.email());
            return "settings";
        }
        profiles.save(user.id(), form);
        flash.addFlashAttribute("notice", "Profile saved.");
        return "redirect:/";
    }
}
