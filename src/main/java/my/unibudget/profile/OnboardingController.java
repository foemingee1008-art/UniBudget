package my.unibudget.profile;

import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import my.unibudget.auth.AppUser;
import my.unibudget.goal.GoalForm;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.validation.BindingResult;
import org.springframework.validation.SmartValidator;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/** TEST-ONLY page for first-run setup. The goal fields are validated only when "add a goal" is ticked. */
@Controller
public class OnboardingController {

    private final ProfileService profiles;
    private final OnboardingService onboarding;
    private final SmartValidator validator;

    public OnboardingController(ProfileService profiles, OnboardingService onboarding, SmartValidator validator) {
        this.profiles = profiles;
        this.onboarding = onboarding;
        this.validator = validator;
    }

    @GetMapping("/onboarding")
    public String form(@AuthenticationPrincipal AppUser user, @ModelAttribute("form") ProfileForm form,
                       @ModelAttribute("goal") GoalForm goal) {
        if (profiles.isOnboarded(user.id())) {
            return "redirect:/";
        }
        return "onboarding";
    }

    @PostMapping("/onboarding")
    public String save(@AuthenticationPrincipal AppUser user,
                       @Valid @ModelAttribute("form") ProfileForm form, BindingResult errors,
                       @ModelAttribute("goal") GoalForm goal, BindingResult goalErrors,
                       @RequestParam(defaultValue = "false") boolean addGoal, HttpSession session) {
        if (addGoal) {
            validator.validate(goal, goalErrors);
        }
        if (errors.hasErrors() || goalErrors.hasErrors()) {
            return "onboarding";
        }
        onboarding.complete(user.id(), form, addGoal ? goal : null);
        session.setAttribute(OnboardingInterceptor.SESSION_FLAG, true);
        return "redirect:/";
    }
}
