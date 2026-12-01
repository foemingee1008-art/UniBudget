package my.unibudget.profile;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import my.unibudget.auth.AppUser;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/** Sends signed-in users who have not finished onboarding to /onboarding before any other page. */
@Component
public class OnboardingInterceptor implements HandlerInterceptor {

    static final String SESSION_FLAG = "unibudget.onboarded";

    private final ProfileService profiles;

    public OnboardingInterceptor(ProfileService profiles) {
        this.profiles = profiles;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof AppUser user)) {
            return true;
        }
        HttpSession session = request.getSession();
        if (Boolean.TRUE.equals(session.getAttribute(SESSION_FLAG))) {
            return true;
        }
        if (profiles.isOnboarded(user.id())) {
            session.setAttribute(SESSION_FLAG, true);
            return true;
        }
        response.sendRedirect(request.getContextPath() + "/onboarding");
        return false;
    }
}
