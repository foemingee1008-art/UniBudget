package my.unibudget.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.SecurityContextRepository;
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
    private final SecurityContextRepository contextRepository;

    public AuthController(SupabaseAuthClient supabase, SecurityContextRepository contextRepository) {
        this.supabase = supabase;
        this.contextRepository = contextRepository;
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
            startSession(supabase.signIn(form.getEmail(), form.getPassword()), request, response);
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
            startSession(supabase.signUp(form.getEmail(), form.getPassword()), request, response);
            return "redirect:/onboarding";
        } catch (SupabaseAuthException e) {
            form.setPassword(null);
            model.addAttribute("error", e.getMessage());
            return "auth/signup";
        }
    }

    private void startSession(AppUser user, HttpServletRequest request, HttpServletResponse response) {
        // New session id on sign-in prevents session fixation.
        if (request.getSession(false) != null) {
            request.changeSessionId();
        }
        var authentication = UsernamePasswordAuthenticationToken.authenticated(
                user, null, List.of(new SimpleGrantedAuthority("ROLE_STUDENT")));
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        contextRepository.saveContext(context, request, response);
    }
}
