package my.unibudget.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;

/** /login and /signup. Sign-out is handled by Spring Security at POST /logout. */
@Controller
public class AuthController {

    private final SupabaseAuthClient supabase;
    private final SessionAuthenticator sessions;

    public AuthController(SupabaseAuthClient supabase, SessionAuthenticator sessions) {
        this.supabase = supabase;
        this.sessions = sessions;
    }

    @GetMapping("/login")
    public String loginPage(@ModelAttribute("form") CredentialsForm form) {
        return "auth/login";
    }

    @PostMapping("/login")
    public String login(@Valid @ModelAttribute("form") CredentialsForm form, BindingResult errors, Model model,
                        HttpServletRequest request, HttpServletResponse response) {
        if (errors.hasErrors()) {
            form.setPassword(null);
            return "auth/login";
        }
        try {
            sessions.signIn(supabase.signIn(form.getEmail(), form.getPassword()), request, response);
            return "redirect:/";
        } catch (SupabaseAuthException e) {
            form.setPassword(null);
            model.addAttribute("error", e.getMessage());
            return "auth/login";
        }
    }

    @GetMapping("/signup")
    public String signupPage(@ModelAttribute("form") CredentialsForm form) {
        return "auth/signup";
    }

    @PostMapping("/signup")
    public String signup(@Valid @ModelAttribute("form") CredentialsForm form, BindingResult errors, Model model,
                         HttpServletRequest request, HttpServletResponse response) {
        if (errors.hasErrors()) {
            form.setPassword(null);
            return "auth/signup";
        }
        try {
            sessions.signIn(supabase.signUp(form.getEmail(), form.getPassword()), request, response);
            return "redirect:/onboarding";
        } catch (SupabaseAuthException e) {
            form.setPassword(null);
            model.addAttribute("error", e.getMessage());
            return "auth/signup";
        }
    }
}
