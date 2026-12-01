package my.unibudget.profile;

import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import my.unibudget.auth.AppUser;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;

/** First-run financial setup. The optional first goal is created on /goals/new right after. */
@Controller
public class OnboardingController {

    private final ProfileService profiles;

    public OnboardingController(ProfileService profiles) {
        this.profiles = profiles;
    }

    @GetMapping("/onboarding")
    public String form(@AuthenticationPrincipal AppUser user, @ModelAttribute("form") ProfileForm form) {
        if (profiles.isOnboarded(user.id())) {
            return "redirect:/";
        }
        return "onboarding";
    }

    @PostMapping("/onboarding")
    public String save(@AuthenticationPrincipal AppUser user, @Valid @ModelAttribute("form") ProfileForm form,
                       BindingResult errors, HttpSession session) {
        if (errors.hasErrors()) {
            return "onboarding";
        }
        profiles.save(user.id(), form);
        session.setAttribute(OnboardingInterceptor.SESSION_FLAG, true);
        return "redirect:/goals/new?onboarding";
    }
}
